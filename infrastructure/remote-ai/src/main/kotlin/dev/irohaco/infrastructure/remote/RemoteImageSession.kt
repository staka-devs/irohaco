package dev.irohaco.infrastructure.remote

import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.ImageSession
import dev.irohaco.core.contracts.MadeImages
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteImageSessions
import dev.irohaco.core.contracts.RemoteModel
import dev.irohaco.core.contracts.RemoteProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * A remote model that makes images (ADR-0032). Each request first asks [authorize], which knows what it carries, and is
 * not sent when refused; a failure is thrown as [dev.irohaco.core.contracts.RemoteCallException] and nothing else is tried.
 */
class RemoteImageSession(
    private val protocol: RemoteProtocol,
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val authorize: suspend () -> EgressDecision,
    private val timeoutMs: Int = TIMEOUT_MS,
    /** The user's [dev.irohaco.core.contracts.GenerationParameter] values, by path. */
    private val parameters: Map<String, String> = emptyMap(),
) : ImageSession {
    private val format: ImageFormat = when (protocol) {
        RemoteProtocol.OPENAI_IMAGES -> OpenAiImages
        RemoteProtocol.OPENROUTER_IMAGES -> OpenRouterImages
        RemoteProtocol.GEMINI_GENERATE_CONTENT -> GeminiImages
        else -> throw IllegalArgumentException("$protocol does not make images")
    }

    override suspend fun make(prompt: String, sources: List<ByteArray>): MadeImages {
        val decision = authorize()
        if (decision is EgressDecision.Denied) throw EgressDeniedException(decision)
        val images = sources.map(::Image)
        val body = withParameters(format.body(model, prompt, images), protocol, parameters)
        return withContext(Dispatchers.IO) {
            post(baseUrl.trimEnd('/') + format.path(model, images.isNotEmpty()), format.headers(apiKey), body, apiKey, timeoutMs) {
                format.read(JSONObject(it.readText()))
            }
        }
    }

    private companion object {
        // Making an image takes far longer than writing an answer.
        const val TIMEOUT_MS = 180_000
    }
}

object RemoteImageSessionFactory : RemoteImageSessions {
    override fun open(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend () -> EgressDecision) =
        RemoteImageSession(connection.protocol, connection.baseUrl, apiKey, model.modelId, authorize, parameters = model.parameters)
}

/** How one image API format asks and answers (ARCHITECTURE §9.1). */
internal interface ImageFormat {
    fun path(model: String, edit: Boolean): String

    fun headers(apiKey: String): Map<String, String>

    fun body(model: String, prompt: String, sources: List<Image>): JSONObject

    fun read(response: JSONObject): MadeImages
}

/** OpenAI Images: `POST /images/generations`, or `/images/edits` with the photos as data URLs; images in `data[].b64_json`. */
internal object OpenAiImages : ImageFormat {
    override fun path(model: String, edit: Boolean) = if (edit) "/images/edits" else "/images/generations"

    override fun headers(apiKey: String) = mapOf("Authorization" to "Bearer $apiKey")

    override fun body(model: String, prompt: String, sources: List<Image>): JSONObject = JSONObject()
        .put("model", model)
        .put("prompt", prompt)
        .put("n", 1)
        .apply { if (sources.isNotEmpty()) put("images", JSONArray(sources.map { JSONObject().put("image_url", it.dataUrl) })) }

    override fun read(response: JSONObject) = MadeImages(base64Data(response))
}

/** OpenRouter Images: `POST /images`, the photos as `input_references`; images in `data[].b64_json`, the default. */
internal object OpenRouterImages : ImageFormat {
    override fun path(model: String, edit: Boolean) = "/images"

    override fun headers(apiKey: String) = mapOf("Authorization" to "Bearer $apiKey")

    override fun body(model: String, prompt: String, sources: List<Image>): JSONObject = JSONObject()
        .put("model", model)
        .put("prompt", prompt)
        .put("n", 1)
        .apply {
            if (sources.isNotEmpty()) {
                put("input_references", JSONArray(sources.map { JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it.dataUrl)) }))
            }
        }

    override fun read(response: JSONObject) = MadeImages(base64Data(response))
}

/**
 * Gemini generateContent: `POST /models/{model}:generateContent` with the words and inline photos, asking for text and an
 * image back; images in `candidates[0].content.parts[].inlineData`, thoughts left out.
 */
internal object GeminiImages : ImageFormat {
    override fun path(model: String, edit: Boolean) = "/models/${model.removePrefix("models/")}:generateContent"

    override fun headers(apiKey: String) = mapOf("x-goog-api-key" to apiKey)

    override fun body(model: String, prompt: String, sources: List<Image>): JSONObject {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        sources.forEach { parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", it.mediaType).put("data", it.base64))) }
        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
    }

    override fun read(response: JSONObject): MadeImages {
        val parts = response.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
        val shown = (0 until parts.length()).mapNotNull(parts::optJSONObject).filterNot { it.optBoolean("thought") }
        val images = shown.mapNotNull { (it.optJSONObject("inlineData") ?: it.optJSONObject("inline_data"))?.optString("data")?.takeIf(String::isNotEmpty) }
        val text = shown.mapNotNull { part -> part.optString("text").takeIf { it.isNotBlank() } }.joinToString("\n").ifEmpty { null }
        return MadeImages(images.map(Base64.getDecoder()::decode), text)
    }
}

/** `data[].b64_json` of the OpenAI-shaped image APIs; `data` may be missing when nothing was made. */
private fun base64Data(response: JSONObject): List<ByteArray> {
    val data = response.optJSONArray("data") ?: return emptyList()
    return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("b64_json")?.takeIf(String::isNotEmpty) }.map(Base64.getDecoder()::decode)
}
