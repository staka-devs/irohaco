package dev.irohaco.infrastructure.remote

import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.RemoteProtocol
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolResult
import dev.irohaco.core.contracts.ToolSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** How one API format sends tools and the conversation with them, and reads the calls back (ADR-0034). */
internal interface ToolFormat {
    fun path(model: String): String

    fun headers(apiKey: String): Map<String, String>

    fun body(model: String, instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): JSONObject

    fun reply(response: JSONObject): AgentMessage.Reply
}

/** A remote model with tools; each step is one request, checked by [authorize] first, and is not streamed. */
internal class RemoteToolSession(
    private val protocol: RemoteProtocol,
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val authorize: suspend () -> EgressDecision,
    private val parameters: Map<String, String> = emptyMap(),
    private val timeoutMs: Int = 60_000,
) : ToolSession {
    private val format: ToolFormat = when (protocol) {
        RemoteProtocol.OPENAI_CHAT -> ChatTools
        RemoteProtocol.OPENAI_RESPONSES -> ResponsesTools
        RemoteProtocol.ANTHROPIC_MESSAGES -> AnthropicTools
        RemoteProtocol.GEMINI_CHAT -> GeminiTools
        else -> throw IllegalArgumentException("$protocol has no tools")
    }

    override suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply {
        val decision = authorize()
        if (decision is EgressDecision.Denied) throw EgressDeniedException(decision)
        val body = withParameters(format.body(model, instruction, tools, messages), protocol, parameters)
        return withContext(Dispatchers.IO) {
            post(baseUrl.trimEnd('/') + format.path(model), format.headers(apiKey), body, apiKey, timeoutMs) { format.reply(JSONObject(it.readText())) }
        }
    }
}

/** A call's arguments; ones that do not read as a JSON object count as none, and the tool says what it lacks. */
internal fun arguments(json: String): Map<String, Any?> = runCatching { plain(JSONObject(json)) }.getOrDefault(emptyMap())

private fun plain(obj: JSONObject): Map<String, Any?> = obj.keys().asSequence().associateWith { plain(obj.get(it)) }

private fun plain(value: Any?): Any? = when (value) {
    JSONObject.NULL -> null
    is JSONObject -> plain(value)
    is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
    else -> value
}

private fun images(results: List<ToolResult>) = results.flatMap { r -> r.images.map(::Image) }

/** OpenAI Chat Completions: `tools` of type function; a result is a `tool` message, its images a user message after. */
internal object ChatTools : ToolFormat {
    override fun path(model: String) = ChatCompletions.path(model, stream = false)

    override fun headers(apiKey: String) = ChatCompletions.headers(apiKey)

    override fun body(model: String, instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): JSONObject {
        val out = JSONArray().put(JSONObject().put("role", "system").put("content", instruction))
        messages.forEach { m ->
            when (m) {
                is AgentMessage.Question -> out.put(JSONObject().put("role", "user").put("content", m.text))
                is AgentMessage.Reply -> out.put(JSONObject(m.raw))
                is AgentMessage.Results -> {
                    m.results.forEach { out.put(JSONObject().put("role", "tool").put("tool_call_id", it.callId).put("content", it.text)) }
                    val shown = images(m.results)
                    if (shown.isNotEmpty()) {
                        out.put(
                            JSONObject().put("role", "user").put(
                                "content",
                                JSONArray(shown.map { JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it.dataUrl)) }),
                            ),
                        )
                    }
                }
            }
        }
        return JSONObject().put("model", model).put("messages", out).put(
            "tools",
            JSONArray(tools.map { t -> JSONObject().put("type", "function").put("function", JSONObject().put("name", t.name).put("description", t.description).put("parameters", JSONObject(t.schema))) }),
        )
    }

    override fun reply(response: JSONObject): AgentMessage.Reply {
        val message = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val calls = message.optJSONArray("tool_calls")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { c ->
                val f = c.getJSONObject("function")
                ToolCall(c.getString("id"), f.getString("name"), arguments(f.optString("arguments")))
            }
        }.orEmpty()
        return AgentMessage.Reply(if (message.isNull("content")) "" else message.optString("content"), calls, message.toString())
    }
}

/** OpenAI Responses: function tools; the reply's output items go back in as they came, each result as a `function_call_output`. */
internal object ResponsesTools : ToolFormat {
    override fun path(model: String) = Responses.path(model, stream = false)

    override fun headers(apiKey: String) = Responses.headers(apiKey)

    override fun body(model: String, instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): JSONObject {
        val input = JSONArray()
        messages.forEach { m ->
            when (m) {
                is AgentMessage.Question -> input.put(JSONObject().put("role", "user").put("content", m.text))
                is AgentMessage.Reply -> JSONArray(m.raw).let { items -> (0 until items.length()).forEach { input.put(items.get(it)) } }
                is AgentMessage.Results -> {
                    m.results.forEach { input.put(JSONObject().put("type", "function_call_output").put("call_id", it.callId).put("output", it.text)) }
                    val shown = images(m.results)
                    if (shown.isNotEmpty()) {
                        input.put(JSONObject().put("role", "user").put("content", JSONArray(shown.map { JSONObject().put("type", "input_image").put("image_url", it.dataUrl) })))
                    }
                }
            }
        }
        return JSONObject().put("model", model).put("instructions", instruction).put("input", input).put(
            "tools",
            JSONArray(tools.map { t -> JSONObject().put("type", "function").put("name", t.name).put("description", t.description).put("parameters", JSONObject(t.schema)) }),
        )
    }

    override fun reply(response: JSONObject): AgentMessage.Reply {
        val output = response.getJSONArray("output")
        val items = (0 until output.length()).map { output.getJSONObject(it) }
        val calls = items.filter { it.optString("type") == "function_call" }.map { ToolCall(it.getString("call_id"), it.getString("name"), arguments(it.optString("arguments"))) }
        return AgentMessage.Reply(Responses.text(response), calls, output.toString())
    }
}

/** Anthropic Messages: `tools` with an `input_schema`; results are `tool_result` blocks, images inside them. */
internal object AnthropicTools : ToolFormat {
    override fun path(model: String) = AnthropicMessages.path(model, stream = false)

    override fun headers(apiKey: String) = AnthropicMessages.headers(apiKey)

    override fun body(model: String, instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): JSONObject {
        val out = JSONArray()
        messages.forEach { m ->
            when (m) {
                is AgentMessage.Question -> out.put(JSONObject().put("role", "user").put("content", m.text))
                is AgentMessage.Reply -> out.put(JSONObject().put("role", "assistant").put("content", JSONArray(m.raw)))
                is AgentMessage.Results -> out.put(
                    JSONObject().put("role", "user").put(
                        "content",
                        JSONArray(
                            m.results.map { r ->
                                val content = JSONArray().put(JSONObject().put("type", "text").put("text", r.text))
                                r.images.map(::Image).forEach {
                                    content.put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", it.mediaType).put("data", it.base64)))
                                }
                                JSONObject().put("type", "tool_result").put("tool_use_id", r.callId).put("content", content)
                            },
                        ),
                    ),
                )
            }
        }
        return JSONObject().put("model", model).put("max_tokens", MAX_TOKENS).put("system", instruction).put("messages", out).put(
            "tools",
            JSONArray(tools.map { t -> JSONObject().put("name", t.name).put("description", t.description).put("input_schema", JSONObject(t.schema)) }),
        )
    }

    override fun reply(response: JSONObject): AgentMessage.Reply {
        val content = response.getJSONArray("content")
        val blocks = (0 until content.length()).map { content.getJSONObject(it) }
        val calls = blocks.filter { it.optString("type") == "tool_use" }.map { ToolCall(it.getString("id"), it.getString("name"), it.optJSONObject("input")?.let(::plain).orEmpty()) }
        return AgentMessage.Reply(AnthropicMessages.text(response), calls, content.toString())
    }

    // Room for the answer after the model's tool calls; the plain answer's 1,024 can cut it short.
    private const val MAX_TOKENS = 4096
}

/**
 * Gemini generateContent: `functionDeclarations` with a JSON Schema. The model's content goes back as it came, with its thought
 * signatures, which Gemini 3 and later require on every call of the turn; each result is a `functionResponse`, its images
 * inside it as parts it points to (multimodal function responses, Gemini 3 and later).
 */
internal object GeminiTools : ToolFormat {
    override fun path(model: String) = GeminiChat.path(model, stream = false)

    override fun headers(apiKey: String) = GeminiChat.headers(apiKey)

    override fun body(model: String, instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): JSONObject {
        val contents = JSONArray()
        messages.forEach { m ->
            when (m) {
                is AgentMessage.Question -> contents.put(GeminiChat.textContent(m.text).put("role", "user"))
                is AgentMessage.Reply -> contents.put(JSONObject(m.raw))
                is AgentMessage.Results -> contents.put(JSONObject().put("role", "user").put("parts", JSONArray(m.results.map(::response))))
            }
        }
        val declarations = JSONArray(tools.map { t -> JSONObject().put("name", t.name).put("description", t.description).put("parametersJsonSchema", JSONObject(t.schema)) })
        return JSONObject()
            .put("systemInstruction", GeminiChat.textContent(instruction))
            .put("contents", contents)
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
    }

    private fun response(result: ToolResult): JSONObject {
        val images = result.images.map(::Image)
        val names = images.mapIndexed { i, image -> "${result.callId}-$i." + image.mediaType.substringAfter('/') }
        val output = JSONObject().put("result", result.text)
        if (images.isNotEmpty()) output.put("images", JSONArray(names.map { JSONObject().put("\$ref", it) }))
        val call = JSONObject().put("name", result.name).put("response", output)
        if (!result.callId.startsWith(UNNUMBERED)) call.put("id", result.callId)
        if (images.isNotEmpty()) {
            call.put(
                "parts",
                JSONArray(images.mapIndexed { i, image -> JSONObject().put("inlineData", JSONObject().put("displayName", names[i]).put("mimeType", image.mediaType).put("data", image.base64)) }),
            )
        }
        return JSONObject().put("functionResponse", call)
    }

    override fun reply(response: JSONObject): AgentMessage.Reply {
        val parts = GeminiChat.parts(response)
        // A call without an id is answered by its name alone; the place in the reply keeps two such calls apart here.
        val calls = parts.mapIndexedNotNull { i, part ->
            part.optJSONObject("functionCall")?.let { c -> ToolCall(c.optString("id").ifEmpty { "$UNNUMBERED$i" }, c.getString("name"), c.optJSONObject("args")?.let(::plain).orEmpty()) }
        }
        val content = JSONObject().put("role", "model").put("parts", JSONArray(parts))
        return AgentMessage.Reply(GeminiChat.text(response), calls, content.toString())
    }

    private const val UNNUMBERED = "gemini-call-"
}
