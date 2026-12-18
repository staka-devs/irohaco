package dev.irohaco.infrastructure.remote

import android.graphics.Bitmap
import android.graphics.Color
import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.AnswerSession
import dev.irohaco.core.contracts.CapabilityProbe
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.ModelCapability
import dev.irohaco.core.contracts.ProbedModel
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteFailure
import dev.irohaco.core.contracts.RemoteProtocol
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * The connection test (ADR-0032): a sample sentence, then the sample image, then the sentence streamed.
 * Only what answers is kept; a model that cannot even answer the sentence fails the test. Nothing of the
 * user's goes out, so it needs no grant, only the user's tap that starts it.
 */
class RemoteCapabilityProbe(private val timeoutMs: Int = 30_000) : CapabilityProbe {
    override suspend fun probe(connection: RemoteConnection, apiKey: String, modelId: String): ProbedModel {
        if (connection.protocol in EMBEDDING) return embeddings(connection, apiKey, modelId)
        if (connection.protocol.makesImages) return images(connection, apiKey, modelId)
        fun session(streaming: Boolean): AnswerSession =
            if (connection.protocol == RemoteProtocol.ACP) AcpAnswerSession(connection.baseUrl, modelId, streaming, { EgressDecision.Allowed }, maxOf(timeoutMs, AcpAnswerSession.TIMEOUT_MS))
            else RemoteAnswerSession(connection.protocol, connection.baseUrl, apiKey, modelId, streaming, { EgressDecision.Allowed }, timeoutMs)
        val found = mutableSetOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_TEXT)
        check(session(streaming = false).answer(INSTRUCTION, emptyList(), TEXT).isNotBlank()) { "The model sent back no text" }
        if (works { session(streaming = false).answer(INSTRUCTION, listOf(sampleImage()), IMAGE).isNotBlank() }) found += ModelCapability.INPUT_IMAGE
        if (works { session(streaming = true).answer(INSTRUCTION, emptyList(), TEXT).isNotBlank() }) found += ModelCapability.STREAMING
        if (callsTools(connection, apiKey, modelId)) found += ModelCapability.TOOLS
        return ProbedModel(found)
    }

    /** The sample sentence, whose vector gives the length, then the sample image where the format can carry one. */
    private suspend fun embeddings(connection: RemoteConnection, apiKey: String, modelId: String): ProbedModel = withContext(Dispatchers.IO) {
        val session = RemoteEmbeddingSession(connection.protocol, connection.baseUrl, apiKey, modelId, { EgressDecision.Allowed }, timeoutMs)
        val dimension = session.embedText(TEXT).size
        val found = mutableSetOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_EMBEDDING)
        if (connection.protocol == RemoteProtocol.GEMINI_EMBED_CONTENT && works { session.embedImage(sampleImage()).isNotEmpty() }) found += ModelCapability.INPUT_IMAGE
        ProbedModel(found, dimension)
    }

    /**
     * The sample image changed, which shows the model takes a photo; when that is refused, a picture made from words. Each
     * is billed as an image, so only one goes out when the first works, at the lowest quality the format has.
     */
    private suspend fun images(connection: RemoteConnection, apiKey: String, modelId: String): ProbedModel {
        val session = RemoteImageSession(
            connection.protocol, connection.baseUrl, apiKey, modelId, { EgressDecision.Allowed }, maxOf(timeoutMs, IMAGE_TIMEOUT_MS),
            parameters = mapOf("quality" to "low"),
        )
        val found = setOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_IMAGE)
        if (works { session.make(CHANGE, listOf(sampleImage(IMAGE_SIDE))).images.isNotEmpty() }) return ProbedModel(found + ModelCapability.INPUT_IMAGE)
        check(session.make(DRAW, emptyList()).images.isNotEmpty()) { "The model sent back no image" }
        return ProbedModel(found)
    }

    /** The sample tool, which takes nothing and returns nothing: the model passes if it calls it. */
    override suspend fun callsTools(connection: RemoteConnection, apiKey: String, modelId: String): Boolean =
        connection.protocol in TOOL_PROTOCOLS && works { calls(connection, apiKey, modelId) }

    /** An agent gets the sample tool as the app's MCP server, as it gets the library's. */
    private suspend fun calls(connection: RemoteConnection, apiKey: String, modelId: String): Boolean =
        (if (connection.protocol == RemoteProtocol.ACP) AcpToolSession(connection.baseUrl, modelId, { EgressDecision.Allowed }, maxOf(timeoutMs, AcpAnswerSession.TIMEOUT_MS))
        else RemoteToolSession(connection.protocol, connection.baseUrl, apiKey, modelId, { EgressDecision.Allowed }, timeoutMs = timeoutMs)).use { session ->
            session.step(INSTRUCTION, listOf(AgentTool(TOOL, "Says the current time.", """{"type": "object", "properties": {}}""")), listOf(AgentMessage.Question("Call $TOOL.")))
                .calls.any { it.name == TOOL }
        }

    /** A refused image or stream only leaves that capability out; a rate limit or a cancel is still thrown. */
    private suspend fun works(call: suspend () -> Boolean): Boolean = try {
        call()
    } catch (e: CancellationException) {
        throw e
    } catch (e: RemoteCallException) {
        if (e.failure is RemoteFailure.Failed) false else throw e
    } catch (e: JSONException) {
        false // an answer in a shape the format does not read
    }

    private companion object {
        val EMBEDDING = setOf(RemoteProtocol.OPENAI_EMBEDDINGS, RemoteProtocol.GEMINI_EMBED_CONTENT)
        const val INSTRUCTION = "Answer in one short line."
        const val TEXT = "Reply with the word OK."
        const val IMAGE = "What color is the left half of this image?"
        const val TOOL = "get_time"
        const val CHANGE = "Make the red half of this image green."
        const val DRAW = "A red circle on a white background."
        const val IMAGE_TIMEOUT_MS = 180_000
        const val IMAGE_SIDE = 256
        val TOOL_PROTOCOLS = setOf(RemoteProtocol.OPENAI_CHAT, RemoteProtocol.OPENAI_RESPONSES, RemoteProtocol.ANTHROPIC_MESSAGES, RemoteProtocol.GEMINI_CHAT, RemoteProtocol.ACP)

        /** Red on the left, blue on the right: the app's own sample, not one of the user's photos. */
        fun sampleImage(side: Int = 64): ByteArray {
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            for (x in 0 until side) for (y in 0 until side) bitmap.setPixel(x, y, if (x < side / 2) Color.RED else Color.BLUE)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }
    }
}
