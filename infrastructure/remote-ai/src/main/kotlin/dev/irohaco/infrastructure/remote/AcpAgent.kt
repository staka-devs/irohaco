package dev.irohaco.infrastructure.remote

import dev.irohaco.core.application.redactSecrets
import dev.irohaco.core.contracts.AnswerSession
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.ListedModel
import dev.irohaco.core.contracts.ModelKind
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.RemoteFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI

/**
 * An agent that speaks the Agent Client Protocol (ACP v1), such as a coding CLI a bridge in Termux puts on a local port
 * (`tcp://127.0.0.1:8765/<working folder>`). Each question opens its own connection and session, so the bridge starts a
 * fresh agent with nothing of the last question. The app offers the agent no files or terminal, and refuses every
 * permission it asks, so it only answers. The agent sends the question on to its own service; the grants decide whether
 * it gets the question at all.
 */
class AcpAnswerSession(
    private val address: String,
    private val streaming: Boolean,
    private val authorize: suspend () -> EgressDecision,
    private val timeoutMs: Int = TIMEOUT_MS,
) : AnswerSession {
    override suspend fun answer(instruction: String, images: List<ByteArray>, question: String, think: Boolean, onText: (String) -> Unit): String {
        val decision = authorize()
        if (decision is EgressDecision.Denied) throw EgressDeniedException(decision)
        return withContext(Dispatchers.IO) {
            AcpConnection.open(address, timeoutMs).use { agent ->
                agent.initialize()
                val session = agent.call("session/new", JSONObject().put("cwd", agent.folder).put("mcpServers", JSONArray())).getString("sessionId")
                // ACP has no system prompt, so the instruction goes first in the same message.
                val prompt = JSONArray().put(JSONObject().put("type", "text").put("text", "$instruction\n\n$question"))
                images.map(::Image).forEach { prompt.put(JSONObject().put("type", "image").put("mimeType", it.mediaType).put("data", it.base64)) }
                val text = StringBuilder()
                agent.call("session/prompt", JSONObject().put("sessionId", session).put("prompt", prompt)) { update ->
                    ensureActive()
                    val content = update.optJSONObject("content")
                    if (update.optString("sessionUpdate") == "agent_message_chunk" && content?.optString("type") == "text") {
                        text.append(content.getString("text"))
                        if (streaming) onText(text.toString())
                    }
                }
                text.toString()
            }
        }
    }

    override suspend fun warm() = Unit

    override fun close() = Unit

    companion object {
        /** An agent starts its CLI and then thinks before its first word, so a read waits longer than a web API's. */
        const val TIMEOUT_MS = 120_000

        /** The agent itself, as its `initialize` names it, for the model step; there is nothing else to pick. */
        suspend fun list(address: String, timeoutMs: Int = TIMEOUT_MS): List<ListedModel> = withContext(Dispatchers.IO) {
            AcpConnection.open(address, timeoutMs).use { agent ->
                val result = agent.initialize()
                val info = result.optJSONObject("agentInfo")
                val image = result.optJSONObject("agentCapabilities")?.optJSONObject("promptCapabilities")?.optBoolean("image")?.takeIf { it } // left out is not "blind"
                listOf(ListedModel(info?.optString("name")?.ifBlank { null } ?: "agent", info?.optString("title")?.ifBlank { null }, ModelKind.CHAT, image))
            }
        }
    }
}

/** Newline-delimited JSON-RPC 2.0 over a socket, as ACP's stdio transport sends it. */
internal class AcpConnection private constructor(private val socket: Socket, val folder: String) : Closeable {
    private val reader = socket.getInputStream().bufferedReader()
    private val writer = socket.getOutputStream().bufferedWriter()
    private var nextId = 0

    fun initialize(): JSONObject = call(
        "initialize",
        JSONObject()
            .put("protocolVersion", 1)
            .put("clientCapabilities", JSONObject().put("fs", JSONObject().put("readTextFile", false).put("writeTextFile", false)).put("terminal", false))
            .put("clientInfo", JSONObject().put("name", "irohaco")),
    )

    /** Sends [method] and reads until its answer, passing each `session/update` to [onUpdate] and answering the agent's requests. */
    fun call(method: String, params: JSONObject, onUpdate: (JSONObject) -> Unit = {}): JSONObject = io {
        val id = nextId++
        send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params))
        answerTo(id, onUpdate)
    }

    private fun answerTo(id: Int, onUpdate: (JSONObject) -> Unit): JSONObject {
        while (true) {
            val line = reader.readLine() ?: throw RemoteCallException(RemoteFailure.Unreachable)
            if (line.isBlank()) continue
            val message = JSONObject(line)
            when {
                message.has("method") && message.has("id") -> refuse(message)
                message.optString("method") == "session/update" -> message.optJSONObject("params")?.optJSONObject("update")?.let(onUpdate)
                message.has("method") -> Unit
                message.optInt("id", -1) == id -> {
                    message.optJSONObject("error")?.let { throw RemoteCallException(failure(it)) }
                    return message.optJSONObject("result") ?: JSONObject()
                }
            }
        }
    }

    /** Every permission is declined and nothing else the agent may ask for was offered (ACP: `cancelled`, -32601). */
    private fun refuse(request: JSONObject) {
        val reply = JSONObject().put("jsonrpc", "2.0").put("id", request.get("id"))
        if (request.getString("method") == "session/request_permission") {
            reply.put("result", JSONObject().put("outcome", JSONObject().put("outcome", "cancelled")))
        } else {
            reply.put("error", JSONObject().put("code", -32601).put("message", "Method not found"))
        }
        send(reply)
    }

    private fun send(message: JSONObject) {
        writer.write(message.toString())
        writer.write("\n")
        writer.flush()
    }

    override fun close() = socket.close()

    companion object {
        /** -32000 is ACP's "authentication required": the user has not signed in on the agent's side. */
        private const val AUTH_REQUIRED = -32000

        private fun failure(error: JSONObject): RemoteFailure {
            val code = error.optInt("code")
            return if (code == AUTH_REQUIRED) RemoteFailure.Unauthorized else RemoteFailure.Failed(code, redactSecrets(error.optString("message")).take(500))
        }

        fun open(address: String, timeoutMs: Int): AcpConnection = io {
            val uri = URI(address.trim())
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(uri.host.trim('[', ']'), uri.port), timeoutMs)
                socket.soTimeout = timeoutMs
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            AcpConnection(socket, uri.path.ifEmpty { "/" })
        }

        /** A silent agent is a timeout and a closed or refused port is unreachable, as for a web API. */
        private inline fun <T> io(block: () -> T): T = try {
            block()
        } catch (e: SocketTimeoutException) {
            throw RemoteCallException(RemoteFailure.Timeout)
        } catch (e: RemoteCallException) {
            throw e
        } catch (e: IOException) {
            throw RemoteCallException(RemoteFailure.Unreachable)
        }
    }
}
