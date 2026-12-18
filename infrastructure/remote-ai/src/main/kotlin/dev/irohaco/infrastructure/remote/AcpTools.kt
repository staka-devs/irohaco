package dev.irohaco.infrastructure.remote

import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolResult
import dev.irohaco.core.contracts.ToolSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64

/**
 * The agent with the app's library tools (ADR-0034). The agent runs its own loop, so the app gives it the tools as an MCP
 * server on 127.0.0.1 for this question, behind a token only this agent is told. Each [step] lets the agent go on until
 * it calls a tool or ends its turn: a call comes back as any model's would, the app runs it as it runs every tool
 * (with the grants applied to what it returns), and the next step hands the result to the agent. Every step asks
 * [authorize] first, as for any remote model. An agent that cannot reach an MCP server over HTTP answers without tools.
 */
class AcpToolSession(
    private val address: String,
    private val model: String,
    private val authorize: suspend () -> EgressDecision,
    private val timeoutMs: Int = AcpAnswerSession.TIMEOUT_MS,
) : ToolSession {
    private sealed interface Event {
        class Call(val call: ToolCall, val result: CompletableDeferred<ToolResult>) : Event

        class Ended(val text: String) : Event
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val waiting = mutableMapOf<String, CompletableDeferred<ToolResult>>()
    private var agent: AcpConnection? = null
    private var server: McpServer? = null
    private var session: String? = null
    private var turn: Deferred<Unit>? = null

    /** All the agent said in this turn so far, and how much of it a step has already returned. */
    @Volatile private var said = ""
    private var returned = 0

    override suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply {
        val decision = authorize()
        if (decision is EgressDecision.Denied) throw EgressDeniedException(decision)
        when (val last = messages.last()) {
            is AgentMessage.Results -> last.results.forEach { waiting.remove(it.callId)?.complete(it) }
            // A question after the agent ended its turn, such as the app asking it to answer again: a new turn.
            is AgentMessage.Question -> if (agent == null) begin(instruction, tools, last.text) else ask(last.text)
            is AgentMessage.Reply -> Unit
        }
        return next()
    }

    /** Waits for the agent to call a tool or end its turn; a failed turn is thrown here. */
    private suspend fun next(): AgentMessage.Reply {
        val event = select {
            events.onReceive { it }
            checkNotNull(turn).onAwait { events.receive() }
        }
        val calls = mutableListOf<ToolCall>()
        var ended = false
        generateSequence(event) { events.tryReceive().getOrNull() }.forEach {
            when (it) {
                is Event.Call -> calls += it.call.also { call -> waiting[call.id] = it.result }
                is Event.Ended -> { ended = true; said = it.text }
            }
        }
        // Only what came since the last step: the words before a call are not the answer.
        val all = said
        return AgentMessage.Reply(all.substring(minOf(returned, all.length)), if (ended) emptyList() else calls, "").also { returned = all.length }
    }

    private suspend fun begin(instruction: String, tools: List<AgentTool>, question: String) {
        val opened = withContext(Dispatchers.IO) { AcpConnection.open(address, timeoutMs) }
        agent = opened
        val init = withContext(Dispatchers.IO) { opened.initialize() }
        val http = init.optJSONObject("agentCapabilities")?.optJSONObject("mcpCapabilities")?.optBoolean("http") == true
        val servers = JSONArray()
        if (http && tools.isNotEmpty()) {
            val mcp = McpServer(tools) { call -> CompletableDeferred<ToolResult>().also { events.trySend(Event.Call(call, it)) }.await() }
            server = mcp
            scope.launch { mcp.serve(scope) }
            servers.put(
                JSONObject().put("type", "http").put("name", "irohaco").put("url", mcp.url)
                    .put("headers", JSONArray().put(JSONObject().put("name", "Authorization").put("value", "Bearer ${mcp.token}"))),
            )
        }
        session = withContext(Dispatchers.IO) { opened.newSession(model, servers).getString("sessionId") }
        // ACP has no system prompt, so the instruction goes first in the same message.
        ask("$instruction\n\n$question")
    }

    private fun ask(question: String) {
        val agent = checkNotNull(agent)
        val blocks = JSONArray().put(JSONObject().put("type", "text").put("text", question))
        said = ""
        returned = 0
        turn = scope.async { events.send(Event.Ended(agent.prompt(checkNotNull(session), blocks) { said = it })) }
    }

    /** Closes the agent's connection, which the bridge ends it on, and the tools' port. */
    override fun close() {
        waiting.values.forEach { it.cancel() }
        runCatching { agent?.close() }
        runCatching { server?.close() }
        scope.cancel()
    }
}

/**
 * The tools as an MCP server over Streamable HTTP, in protocol 2026-07-28: there is no handshake, each request names its
 * version in `_meta` and in the `MCP-Protocol-Version` header, and its `Mcp-Method` and `Mcp-Name` headers must match
 * its body. An agent from before that version opens with `initialize` and is answered in 2025-11-25. Each request gets
 * one JSON reply. It listens on 127.0.0.1 only and refuses a request without [token] or from a web page's origin, as
 * other apps and pages on the device can reach the port too.
 */
internal class McpServer(private val tools: List<AgentTool>, private val run: suspend (ToolCall) -> ToolResult) {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val token: String = ByteArray(32).also(SecureRandom()::nextBytes).let(Base64.getUrlEncoder().withoutPadding()::encodeToString)
    val url = "http://127.0.0.1:${socket.localPort}/mcp"
    private var calls = 0

    fun serve(scope: CoroutineScope) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                return
            }
            scope.launch { client.use { answer(it) } }
        }
    }

    fun close() = socket.close()

    private fun answer(client: Socket) {
        client.soTimeout = 30_000
        val request = runCatching { readRequest(BufferedInputStream(client.getInputStream())) }.getOrNull() ?: return
        val (status, body) = when {
            request.headers["origin"]?.let { runCatching { URI(it).host }.getOrNull() !in LOOPBACK } == true -> 403 to null
            request.headers["authorization"] != "Bearer $token" -> 401 to null
            request.path.substringBefore('?') != "/mcp" -> 404 to null
            request.method != "POST" -> 405 to null
            else -> reply(request)
        }
        val bytes = body?.toString()?.toByteArray() ?: ByteArray(0)
        val head = "HTTP/1.1 $status ${REASONS[status]}\r\n" +
            (if (body != null) "Content-Type: application/json\r\n" else "") +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        runCatching { client.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() } }
    }

    /** One JSON-RPC message: a request gets its answer, a notification 202 and nothing. */
    private fun reply(request: Request): Pair<Int, JSONObject?> {
        val message = runCatching { JSONObject(request.body) }.getOrNull() ?: return 400 to null
        val id = message.opt("id")
        val method = message.optString("method")
        val params = message.optJSONObject("params") ?: JSONObject()
        val version = VERSIONS.first { it.speaks(request.headers, params) }
        version.refusal(request.headers, method, params, id)?.let { return it }
        if (id == null) return 202 to null
        val result = when (method) {
            "initialize" -> version.initialize(params)
            "server/discover" -> JSONObject().put("supportedVersions", JSONArray(VERSIONS.mapNotNull { it.name })).put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("ttlMs", 0).put("cacheScope", "private")
            "ping" -> JSONObject()
            // The list is this question's and this token's, so no one else may keep it.
            "tools/list" -> JSONObject().put("tools", JSONArray(tools.map { JSONObject().put("name", it.name).put("description", it.description).put("inputSchema", JSONObject(it.schema)) }))
                .put("ttlMs", 0).put("cacheScope", "private")
            "tools/call" -> call(params)
            else -> null
        } ?: return version.unknownMethod to rpcError(id, -32601, "Method not found")
        // An older agent reads past the fields it does not know.
        result.put("resultType", "complete").put("_meta", JSONObject().put("io.modelcontextprotocol/serverInfo", SERVER))
        return 200 to JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
    }

    private fun call(params: JSONObject): JSONObject {
        val name = params.optString("name")
        if (tools.none { it.name == name }) return JSONObject().put("isError", true).put("content", JSONArray().put(text("No tool named $name")))
        val arguments = params.optJSONObject("arguments")?.toString()?.let(::arguments).orEmpty()
        val result = runBlocking { run(ToolCall("mcp-${synchronized(this) { calls++ }}", name, arguments)) }
        val content = JSONArray().put(text(result.text))
        result.images.map(::Image).forEach { content.put(JSONObject().put("type", "image").put("mimeType", it.mediaType).put("data", it.base64)) }
        return JSONObject().put("content", content).put("isError", false)
    }

    private fun text(value: String) = JSONObject().put("type", "text").put("text", value)

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private fun readRequest(input: InputStream): Request {
        val (method, path) = line(input).split(' ').let { it[0] to it[1] }
        val headers = generateSequence { line(input).takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        require(length in 0..MAX_BODY) { "Too large" }
        val body = ByteArray(length).also { var read = 0; while (read < length) read += input.read(it, read, length - read).also { n -> if (n < 0) throw IOException("Cut short") } }
        return Request(method, path, headers, String(body))
    }

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > MAX_LINE) throw IOException("Line too long")
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private companion object {
        const val MAX_BODY = 1 shl 20
        const val MAX_LINE = 8 * 1024
        /** Newest first: a request is answered in the first version that it speaks. */
        val VERSIONS = listOf(Mcp2026, McpBeforeHandshakeless)
        val LOOPBACK = setOf("127.0.0.1", "localhost", "[::1]")
        val REASONS = mapOf(
            200 to "OK", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
        )
    }
}

private val SERVER: JSONObject get() = JSONObject().put("name", "irohaco").put("version", "1")

private fun rpcError(id: Any?, code: Int, message: String, data: JSONObject? = null) = JSONObject().put("jsonrpc", "2.0").put("id", id)
    .put("error", JSONObject().put("code", code).put("message", message).put("data", data))

/** What differs between MCP versions; the tools are listed and called the same way in all of them. */
internal interface McpVersion {
    /** The version `server/discover` names; null for versions that came before it. */
    val name: String?

    /** The status for a method the server does not have. */
    val unknownMethod: Int

    /** Whether a request with [headers] and [params] is in this version. */
    fun speaks(headers: Map<String, String>, params: JSONObject): Boolean

    /** The answer that refuses the request, or null to go on. */
    fun refusal(headers: Map<String, String>, method: String, params: JSONObject, id: Any?): Pair<Int, JSONObject>?

    /** The answer to `initialize`, or null where the version has no handshake. */
    fun initialize(params: JSONObject): JSONObject?
}

/** 2026-07-28: no handshake; each request names its version, and its headers must match its body. */
internal object Mcp2026 : McpVersion {
    override val name = "2026-07-28"
    override val unknownMethod = 404
    private const val KEY = "io.modelcontextprotocol/protocolVersion"

    private fun version(params: JSONObject) = params.optJSONObject("_meta")?.optString(KEY)?.ifEmpty { null }

    override fun speaks(headers: Map<String, String>, params: JSONObject) = version(params) != null || headers["mcp-protocol-version"] == name

    override fun refusal(headers: Map<String, String>, method: String, params: JSONObject, id: Any?): Pair<Int, JSONObject>? {
        val version = version(params)
        val mismatch = when {
            headers["mcp-protocol-version"] != version -> "MCP-Protocol-Version"
            headers["mcp-method"] != method -> "Mcp-Method"
            method == "tools/call" && headers["mcp-name"]?.let(::headerValue) != params.optString("name") -> "Mcp-Name"
            version != name -> return 400 to rpcError(id, -32022, "Unsupported protocol version", JSONObject().put("supported", JSONArray().put(name)).put("requested", version))
            else -> return null
        }
        return 400 to rpcError(id, -32020, "Header mismatch: $mismatch does not match the body")
    }

    override fun initialize(params: JSONObject): JSONObject? = null

    /** A header value, which the client sends as `=?base64?…?=` when it is not plain ASCII. */
    private fun headerValue(value: String): String? =
        if (value.startsWith("=?base64?") && value.endsWith("?=")) runCatching { String(Base64.getDecoder().decode(value.removeSurrounding("=?base64?", "?="))) }.getOrNull()
        else value
}

/** 2025-11-25 and the versions before it: the client opens with `initialize` and names the version there. */
internal object McpBeforeHandshakeless : McpVersion {
    override val name: String? = null
    override val unknownMethod = 200

    /** The versions an `initialize` may ask for; the first is answered when it asks for another. */
    private val versions = listOf("2025-11-25", "2025-06-18", "2025-03-26")

    override fun speaks(headers: Map<String, String>, params: JSONObject) = true

    override fun refusal(headers: Map<String, String>, method: String, params: JSONObject, id: Any?): Pair<Int, JSONObject>? = null

    override fun initialize(params: JSONObject): JSONObject = JSONObject()
        .put("protocolVersion", params.optString("protocolVersion").takeIf { it in versions } ?: versions.first())
        .put("capabilities", JSONObject().put("tools", JSONObject()))
        .put("serverInfo", SERVER)
}
