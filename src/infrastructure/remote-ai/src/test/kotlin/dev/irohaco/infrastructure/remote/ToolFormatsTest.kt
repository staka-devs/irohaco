package dev.irohaco.infrastructure.remote

import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolResult
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/** Each format reads the model's tool calls and sends the results back in its own shape (ADR-0034). */
@RunWith(RobolectricTestRunner::class)
class ToolFormatsTest {
    private val tools = listOf(AgentTool("search_media", "Search", """{"type": "object", "properties": {}}"""))
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

    private fun conversation(reply: AgentMessage.Reply) = listOf(
        AgentMessage.Question("Where?"),
        reply,
        AgentMessage.Results(listOf(ToolResult(reply.calls.single().id, "search_media", "1 match", listOf(png)))),
    )

    @Test
    fun `anthropic reads tool_use blocks and returns tool_result blocks with the images inside`() {
        val reply = AnthropicTools.reply(JSONObject("""{"content": [{"type": "text", "text": "Let me look."}, {"type": "tool_use", "id": "t1", "name": "search_media", "input": {"words": "beach", "limit": 5, "kind": null}}]}"""))
        assertEquals(listOf(ToolCall("t1", "search_media", mapOf("words" to "beach", "limit" to 5, "kind" to null))), reply.calls)
        assertEquals("Let me look.", reply.text)

        val body = AnthropicTools.body("m", "sys", tools, conversation(reply))
        val messages = body.getJSONArray("messages")
        assertEquals("tool_use", messages.getJSONObject(1).getJSONArray("content").getJSONObject(1).getString("type"))
        val result = messages.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("t1", result.getString("tool_use_id"))
        assertEquals("image/png", result.getJSONArray("content").getJSONObject(1).getJSONObject("source").getString("media_type"))
        assertEquals("object", body.getJSONArray("tools").getJSONObject(0).getJSONObject("input_schema").getString("type"))
    }

    @Test
    fun `chat completions reads tool_calls and sends a tool message, then the images as the user's`() {
        val reply = ChatTools.reply(JSONObject("""{"choices": [{"message": {"role": "assistant", "content": null, "tool_calls": [{"id": "c1", "type": "function", "function": {"name": "search_media", "arguments": "{\"words\": \"beach\"}"}}]}}]}"""))
        assertEquals(listOf(ToolCall("c1", "search_media", mapOf("words" to "beach"))), reply.calls)

        val messages = ChatTools.body("m", "sys", tools, conversation(reply)).getJSONArray("messages")
        assertEquals(listOf("system", "user", "assistant", "tool", "user"), (0 until messages.length()).map { messages.getJSONObject(it).getString("role") })
        assertEquals("c1", messages.getJSONObject(3).getString("tool_call_id"))
        assertEquals("image_url", messages.getJSONObject(4).getJSONArray("content").getJSONObject(0).getString("type"))
    }

    @Test
    fun `gemini sends the model's parts back with their signatures and each result as a functionResponse with its images`() {
        val reply = GeminiTools.reply(
            JSONObject("""{"candidates": [{"content": {"role": "model", "parts": [{"functionCall": {"id": "g1", "name": "search_media", "args": {"words": "beach"}}, "thoughtSignature": "sig-A"}]}}]}"""),
        )
        assertEquals(listOf(ToolCall("g1", "search_media", mapOf("words" to "beach"))), reply.calls)

        val body = GeminiTools.body("m", "sys", tools, conversation(reply))
        assertEquals("sys", body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
        val contents = body.getJSONArray("contents")
        assertEquals(listOf("user", "model", "user"), (0 until contents.length()).map { contents.getJSONObject(it).getString("role") })
        assertEquals("sig-A", contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("thoughtSignature"))
        val response = contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("g1", response.getString("id"))
        assertEquals("search_media", response.getString("name"))
        assertEquals("1 match", response.getJSONObject("response").getString("result"))
        val image = response.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData")
        assertEquals(response.getJSONObject("response").getJSONArray("images").getJSONObject(0).getString("\$ref"), image.getString("displayName"))
        assertEquals("image/png", image.getString("mimeType"))
        val declaration = body.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").getJSONObject(0)
        assertEquals("object", declaration.getJSONObject("parametersJsonSchema").getString("type"))
    }

    @Test
    fun `a gemini call without an id is answered by its name alone`() {
        val reply = GeminiTools.reply(JSONObject("""{"candidates": [{"content": {"parts": [{"functionCall": {"name": "search_media", "args": {}}}]}}]}"""))
        val response = GeminiTools.body("m", "sys", tools, conversation(reply))
            .getJSONArray("contents").getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals(false, response.has("id"))
        assertEquals("search_media", response.getString("name"))
    }

    @Test
    fun `responses reads function_call items and sends them back with a function_call_output`() {
        val reply = ResponsesTools.reply(JSONObject("""{"output": [{"type": "reasoning", "id": "r1", "summary": []}, {"type": "function_call", "id": "fc1", "call_id": "call1", "name": "search_media", "arguments": "{}"}]}"""))
        assertEquals(listOf(ToolCall("call1", "search_media", emptyMap())), reply.calls)

        val input = ResponsesTools.body("m", "sys", tools, conversation(reply)).getJSONArray("input")
        assertEquals("reasoning", input.getJSONObject(1).getString("type"))
        assertEquals("call1", input.getJSONObject(3).getString("call_id"))
        assertEquals("function_call_output", input.getJSONObject(3).getString("type"))
        assertEquals("input_image", input.getJSONObject(4).getJSONArray("content").getJSONObject(0).getString("type"))
    }
}
