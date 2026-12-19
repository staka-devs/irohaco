package dev.irohaco.infrastructure.remote

import dev.irohaco.core.application.ManageEgress
import dev.irohaco.core.application.redactSecrets
import dev.irohaco.core.contracts.AnswerSession
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.ListedModel
import dev.irohaco.core.contracts.ModelKind
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.RemoteFailure
import dev.irohaco.core.contracts.agentFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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
    /** The model the agent offers to switch to; the agent's own name, when it offers none, leaves its model as set. */
    private val model: String,
    private val streaming: Boolean,
    private val authorize: suspend () -> EgressDecision,
    private val timeoutMs: Int = TIMEOUT_MS,
) : AnswerSession {
    override suspend fun answer(instruction: String, images: List<ByteArray>, question: String, think: Boolean, onText: (String) -> Unit): String {
        val decision = authorize()
        if (decision is EgressDecision.Denied) throw EgressDeniedException(decision)
        val agent = withContext(Dispatchers.IO) { AcpConnection.open(address, timeoutMs) }
        // A read blocked on the socket does not see a cancel; closing the socket ends it, and the bridge then ends the agent.
        return coroutineScope {
            val stop = launch { try { awaitCancellation() } finally { agent.close() } }
            try {
                withContext(Dispatchers.IO) { ask(agent, instruction, images, question, onText) }
            } catch (e: RemoteCallException) {
                ensureActive() // the socket closed because the answer was stopped, which is a cancel, not a failure
                throw e
            } finally {
                stop.cancel()
            }
        }
    }

    private fun CoroutineScope.ask(agent: AcpConnection, instruction: String, images: List<ByteArray>, question: String, onText: (String) -> Unit): String =
        agent.use {
            agent.initialize()
            val session = agent.newSession(model).getString("sessionId")
            // ACP has no system prompt, so the instruction goes first in the same message.
            val prompt = JSONArray().put(JSONObject().put("type", "text").put("text", "$instruction\n\n$question"))
            images.map(::Image).forEach { prompt.put(JSONObject().put("type", "image").put("mimeType", it.mediaType).put("data", it.base64)) }
            agent.prompt(session, prompt) { text ->
                ensureActive()
                if (streaming) onText(text)
            }
        }

    override suspend fun warm() = Unit

    override fun close() = Unit

    companion object {
        /** An agent starts its CLI and then thinks before its first word, so a read waits longer than a web API's. */
        const val TIMEOUT_MS = 120_000

        /**
         * The models a new session of the agent offers, for the model step; an agent that offers none is listed as itself,
         * by the name its `initialize` gives. A session is opened for the list, but nothing is asked in it.
         */
        suspend fun list(address: String, timeoutMs: Int = TIMEOUT_MS): List<ListedModel> = withContext(Dispatchers.IO) {
            AcpConnection.open(address, timeoutMs).use { agent ->
                val result = agent.initialize()
                val image = result.optJSONObject("agentCapabilities")?.optJSONObject("promptCapabilities")?.optBoolean("image")?.takeIf { it } // left out is not "blind"
                val offered = AcpConnection.models(agent.newSession(null))?.choices.orEmpty()
                offered.map { (id, name) -> ListedModel(id, name, ModelKind.CHAT, image) }.ifEmpty {
                    val info = result.optJSONObject("agentInfo")
                    listOf(ListedModel(info?.optString("name")?.ifBlank { null } ?: "agent", info?.optString("title")?.ifBlank { null }, ModelKind.CHAT, image))
                }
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

    /**
     * Opens a session in the agent's folder with [mcpServers], and switches it to [model] when the session offers that
     * model and is on another; returns what `session/new` answered.
     */
    fun newSession(model: String?, mcpServers: JSONArray = JSONArray()): JSONObject {
        val result = call("session/new", JSONObject().put("cwd", folder).put("mcpServers", mcpServers))
        val session = result.getString("sessionId")
        val models = models(result)
        if (model != null && models != null && model != models.current && models.choices.any { it.first == model }) {
            if (models.configId != null) call("session/set_config_option", JSONObject().put("sessionId", session).put("configId", models.configId).put("value", model))
            else call("session/set_model", JSONObject().put("sessionId", session).put("modelId", model))
        }
        return result
    }

    /** Sends [blocks] as one turn and returns the agent's text, giving [onText] all of it so far as each piece comes. */
    fun prompt(session: String, blocks: JSONArray, onText: (String) -> Unit = {}): String {
        val text = StringBuilder()
        call("session/prompt", JSONObject().put("sessionId", session).put("prompt", blocks)) { update ->
            val content = update.optJSONObject("content")
            if (update.optString("sessionUpdate") == "agent_message_chunk" && content?.optString("type") == "text") {
                text.append(content.getString("text"))
                onText(text.toString())
            }
        }
        return text.toString()
    }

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

    /** The models a session offers: [configId] names the option that picks one, or is null for the older `session/set_model`. */
    class Models(val configId: String?, val choices: List<Pair<String, String?>>, val current: String?)

    companion object {
        /**
         * What `session/new` offers as models: its `configOptions` entry of category `model`, whose values may come in
         * groups, or, from agents before those options, its `models`. Null when it offers neither.
         */
        fun models(session: JSONObject): Models? {
            session.optJSONArray("configOptions")?.objects()?.firstOrNull { it.optString("category") == "model" }?.let { option ->
                val values = option.optJSONArray("options")?.objects().orEmpty().flatMap { it.optJSONArray("options")?.objects() ?: listOf(it) }
                return Models(
                    option.optString("configId").ifEmpty { option.optString("id") },
                    values.map { it.getString("value") to it.optString("name").ifBlank { null } },
                    option.optString("currentValue").ifEmpty { null },
                )
            }
            val models = session.optJSONObject("models") ?: return null
            return Models(null, models.optJSONArray("availableModels")?.objects().orEmpty().map { it.getString("modelId") to it.optString("name").ifBlank { null } }, models.optString("currentModelId").ifEmpty { null })
        }

        private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

        /** -32000 is ACP's "authentication required": the user has not signed in on the agent's side. */
        private const val AUTH_REQUIRED = -32000

        private fun failure(error: JSONObject): RemoteFailure {
            val code = error.optInt("code")
            return if (code == AUTH_REQUIRED) RemoteFailure.Unauthorized else RemoteFailure.Failed(code, redactSecrets(error.optString("message")).take(500))
        }

        /**
         * Checks the address again, as a stored one may come from a restored backup rather than the settings screen: only
         * this device's own port, and a plain working folder ([agentFolder]); nothing is sent otherwise.
         */
        fun open(address: String, timeoutMs: Int): AcpConnection = io {
            if (ManageEgress.urlKind(address) != ManageEgress.UrlKind.LOCAL_AGENT) {
                throw RemoteCallException(RemoteFailure.Failed(0, "Not an agent's port on this device with a plain working folder"))
            }
            val uri = URI(address.trim())
            val folder = checkNotNull(agentFolder(address))
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(uri.host.trim('[', ']'), uri.port), timeoutMs)
                socket.soTimeout = timeoutMs
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            AcpConnection(socket, folder)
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
