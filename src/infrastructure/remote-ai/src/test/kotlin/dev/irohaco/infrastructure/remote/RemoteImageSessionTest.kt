package dev.irohaco.infrastructure.remote

import com.sun.net.httpserver.HttpServer
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.RemoteProtocol
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetSocketAddress
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The three image formats against a server in the test, never a real API: what is sent and how the images are read. */
@RunWith(RobolectricTestRunner::class)
class RemoteImageSessionTest {
    private class Request(val path: String, val headers: Map<String, String>, val body: JSONObject)

    private val requests = mutableListOf<Request>()
    private var reply = ""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests += Request(
                exchange.requestURI.path,
                exchange.requestHeaders.mapKeys { it.key.lowercase() }.mapValues { it.value.first() },
                JSONObject(exchange.requestBody.bufferedReader().readText()),
            )
            val bytes = reply.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val baseUrl = "http://127.0.0.1:${server.address.port}/v1"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
    private val pngBase64 = Base64.getEncoder().encodeToString(png)

    @After
    fun tearDown() = server.stop(0)

    private fun session(protocol: RemoteProtocol, granted: Boolean = true, parameters: Map<String, String> = emptyMap()) =
        RemoteImageSession(protocol, baseUrl, "sk-test-secret-key", "model-x", {
            if (granted) EgressDecision.Allowed else EgressDecision.Denied(setOf(EgressPayload.QUERY_TEXT), emptySet())
        }, 5_000, parameters)

    @Test
    fun `openai makes an image from words and changes a photo through edits`() = runTest {
        reply = """{"data":[{"b64_json":"$pngBase64"}]}"""
        val made = session(RemoteProtocol.OPENAI_IMAGES, parameters = mapOf("quality" to "low")).make("a cat", emptyList())
        assertEquals(png.toList(), made.images.single().toList())
        val generation = requests.single()
        assertEquals("/v1/images/generations", generation.path)
        assertEquals("Bearer sk-test-secret-key", generation.headers["authorization"])
        assertEquals("a cat", generation.body.getString("prompt"))
        assertEquals("low", generation.body.getString("quality"))
        assertTrue(!generation.body.has("images"))

        session(RemoteProtocol.OPENAI_IMAGES).make("make it snow", listOf(jpeg))
        val edit = requests.last()
        assertEquals("/v1/images/edits", edit.path)
        assertTrue(edit.body.getJSONArray("images").getJSONObject(0).getString("image_url").startsWith("data:image/jpeg;base64,"))
    }

    @Test
    fun `openrouter sends the photo as a reference to its images endpoint`() = runTest {
        reply = """{"data":[{"b64_json":"$pngBase64","media_type":"image/png"}]}"""
        val made = session(RemoteProtocol.OPENROUTER_IMAGES).make("make it snow", listOf(jpeg))
        assertEquals(1, made.images.size)
        val request = requests.single()
        assertEquals("/v1/images", request.path)
        val reference = request.body.getJSONArray("input_references").getJSONObject(0)
        assertEquals("image_url", reference.getString("type"))
        assertTrue(reference.getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,"))
    }

    @Test
    fun `gemini asks for text and an image and leaves thoughts out`() = runTest {
        reply = """{"candidates":[{"content":{"parts":[
            {"text":"thinking","thought":true},
            {"inlineData":{"mimeType":"image/png","data":"AAAA"},"thought":true},
            {"text":"Here it is."},
            {"inlineData":{"mimeType":"image/png","data":"$pngBase64"}}
        ]}}]}"""
        val made = session(RemoteProtocol.GEMINI_GENERATE_CONTENT, parameters = mapOf("generationConfig.imageConfig.aspectRatio" to "16:9", "quality" to "low"))
            .make("make it snow", listOf(jpeg))
        assertEquals(listOf(png.toList()), made.images.map { it.toList() })
        assertEquals("Here it is.", made.text)
        val request = requests.single()
        assertEquals("/v1/models/model-x:generateContent", request.path)
        assertEquals("sk-test-secret-key", request.headers["x-goog-api-key"])
        val parts = request.body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("make it snow", parts.getJSONObject(0).getString("text"))
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inline_data").getString("mime_type"))
        val config = request.body.getJSONObject("generationConfig")
        assertEquals(listOf("TEXT", "IMAGE"), (0 until 2).map { config.getJSONArray("responseModalities").getString(it) })
        assertEquals("16:9", config.getJSONObject("imageConfig").getString("aspectRatio"))
        // A parameter of another format is not sent.
        assertTrue(!request.body.has("quality"))
    }

    @Test
    fun `nothing reaches the server when the grants are off`() = runTest {
        assertFailsWith<EgressDeniedException> { session(RemoteProtocol.OPENAI_IMAGES, granted = false).make("a cat", emptyList()) }
        assertTrue(requests.isEmpty())
    }
}
