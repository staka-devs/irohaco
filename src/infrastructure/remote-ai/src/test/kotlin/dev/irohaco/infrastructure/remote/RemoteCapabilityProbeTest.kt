package dev.irohaco.infrastructure.remote

import com.sun.net.httpserver.HttpServer
import dev.irohaco.core.contracts.ModelCapability
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteFailure
import dev.irohaco.core.contracts.RemoteProtocol
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The connection test keeps only what the model answered (ADR-0032). */
@RunWith(RobolectricTestRunner::class)
class RemoteCapabilityProbeTest {
    private var imageStatus = 200
    private var streams = true
    private var textStatus = 200
    private var callsTools = true
    private var editStatus = 200
    private val paths = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val body = JSONObject(exchange.requestBody.bufferedReader().readText())
            val hasImage = "image_url" in body.toString()
            val stream = body.optBoolean("stream")
            val path = exchange.requestURI.path.also { paths += it }
            val (status, reply) = when {
                textStatus != 200 -> textStatus to "{}"
                path.endsWith("/images/edits") -> editStatus to IMAGE
                path.endsWith("/images/generations") -> 200 to IMAGE
                body.has("tools") -> if (callsTools) 200 to TOOL_CALL else 400 to """{"error":{"message":"tools are not supported"}}"""
                hasImage -> imageStatus to """{"choices":[{"message":{"content":"Red"}}]}"""
                stream && streams -> 200 to "data: {\"choices\":[{\"delta\":{\"content\":\"OK\"}}]}\n\ndata: [DONE]\n\n"
                stream -> 400 to """{"error":{"message":"stream is not supported"}}"""
                else -> 200 to """{"choices":[{"message":{"content":"OK"}}]}"""
            }
            val bytes = reply.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val connection = RemoteConnection("c", RemoteProtocol.OPENAI_CHAT, "http://127.0.0.1:${server.address.port}/v1")

    @After
    fun tearDown() = server.stop(0)

    @Test
    fun `a model that reads images and streams has both kept`() = runTest {
        assertEquals(ModelCapability.entries.toSet() - ModelCapability.INPUT_VIDEO - ModelCapability.OUTPUT_EMBEDDING - ModelCapability.OUTPUT_IMAGE, RemoteCapabilityProbe().probe(connection, "k", "m").capabilities)
    }

    @Test
    fun `what the model refuses is left out`() = runTest {
        imageStatus = 400
        streams = false
        callsTools = false
        assertEquals(setOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_TEXT), RemoteCapabilityProbe().probe(connection, "k", "m").capabilities)
    }

    @Test
    fun `a refused key fails the test`() = runTest {
        textStatus = 401
        assertEquals(RemoteFailure.Unauthorized, assertFailsWith<RemoteCallException> { RemoteCapabilityProbe().probe(connection, "k", "m") }.failure)
    }

    @Test
    fun `an image model that changes the sample is tested with that one request`() = runTest {
        val images = connection.copy(protocol = RemoteProtocol.OPENAI_IMAGES)
        val found = RemoteCapabilityProbe().probe(images, "k", "m").capabilities
        assertEquals(setOf(ModelCapability.INPUT_TEXT, ModelCapability.INPUT_IMAGE, ModelCapability.OUTPUT_IMAGE), found)
        assertEquals(listOf("/v1/images/edits"), paths)
    }

    @Test
    fun `an image model that cannot take a photo is kept for words alone`() = runTest {
        editStatus = 400
        val images = connection.copy(protocol = RemoteProtocol.OPENAI_IMAGES)
        assertEquals(setOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_IMAGE), RemoteCapabilityProbe().probe(images, "k", "m").capabilities)
        assertEquals(listOf("/v1/images/edits", "/v1/images/generations"), paths)
    }

    private companion object {
        const val IMAGE = """{"data":[{"b64_json":"iVBORw=="}]}"""
        const val TOOL_CALL = """{"choices":[{"message":{"content":"","tool_calls":[{"id":"1","type":"function","function":{"name":"get_time","arguments":"{}"}}]}}]}"""
    }
}
