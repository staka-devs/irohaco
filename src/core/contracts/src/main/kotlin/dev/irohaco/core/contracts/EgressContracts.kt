package dev.irohaco.core.contracts

import kotlinx.coroutines.flow.Flow
import java.net.URI

/** What a model is used for; the codes `egress_grants` and `task_model_assignments` store (ARCHITECTURE §9.2). */
enum class TaskType { SEARCH_QUERY, IMAGE_INDEX, VIDEO_INDEX, CAPTION, RAG, OCR_ASSIST, IMAGE_GENERATE, IMAGE_EDIT }

/** A kind of content that could leave the device (ARCHITECTURE §9.2). */
enum class EgressPayload { QUERY_TEXT, IMAGE_PIXELS, VIDEO_FRAMES, VIDEO_BYTES, OCR_TEXT, USER_ANNOTATIONS, GPS_EXIF, PLACE_NAME }

/** One permission: this connection may get this payload for this task. No row means no (ADR-0002). */
data class EgressGrant(val connectionId: String, val task: TaskType, val payload: EgressPayload)

/** The API formats a remote connection can speak (ARCHITECTURE §9.1), with the URL each starts from. */
enum class RemoteProtocol(val displayName: String, val defaultBaseUrl: String) {
    OPENAI_CHAT("OpenAI Chat Completions", "https://api.openai.com/v1"),
    OPENAI_RESPONSES("OpenAI Responses", "https://api.openai.com/v1"),
    ANTHROPIC_MESSAGES("Anthropic Messages", "https://api.anthropic.com/v1"),
    GEMINI_CHAT("Gemini generateContent", "https://generativelanguage.googleapis.com/v1beta"),
    OPENAI_EMBEDDINGS("OpenAI Embeddings", "https://api.openai.com/v1"),
    GEMINI_EMBED_CONTENT("Gemini embedContent", "https://generativelanguage.googleapis.com/v1beta"),
    OPENAI_IMAGES("OpenAI Images", "https://api.openai.com/v1"),
    OPENROUTER_IMAGES("OpenRouter Images", "https://openrouter.ai/api/v1"),
    GEMINI_GENERATE_CONTENT("Gemini Images", "https://generativelanguage.googleapis.com/v1beta"),

    /** An agent on this device, such as a CLI in Termux, put on a local port; the address's path is the agent's working folder. */
    ACP("Agent Client Protocol", "tcp://127.0.0.1:8765/data/data/com.termux/files/home"),
    ;

    /** An agent signs in on its own side, so its connection keeps no key. */
    val needsKey: Boolean get() = this != ACP

    /** Whether the format makes images rather than text or vectors (RemoteImageSession). */
    val makesImages: Boolean get() = this in setOf(OPENAI_IMAGES, OPENROUTER_IMAGES, GEMINI_GENERATE_CONTENT)
}

/**
 * The working folder an agent's address names, which the agent gets as its `cwd`: the path, decoded, or `/` when there is
 * none. Null unless it is a plain absolute path: no `.` or `..` part, encoded or not, no empty part, no backslash or
 * control character, and no query or fragment, so an address cannot point the agent somewhere other than it reads.
 */
fun agentFolder(address: String): String? {
    val uri = runCatching { URI(address.trim()) }.getOrNull() ?: return null
    if (uri.rawQuery != null || uri.rawFragment != null) return null
    val path = uri.path.orEmpty().let { if (it.length > 1) it.removeSuffix("/") else it }.ifEmpty { return "/" }
    if (!path.startsWith("/") || path.any { it == '\\' || it.isISOControl() }) return null
    if (path != "/" && path.substring(1).split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
    return path
}

/** [LOCAL_AGENT]: a port on this device an agent listens on, which only the agent's format takes. */
enum class UrlKind { HTTPS, PLAIN_HTTP, LOCAL_AGENT, INVALID }

/** Plain http sends the key and the photos unencrypted, so the screen warns before adding it (PRD §10). */
fun urlKind(url: String): UrlKind {
    val uri = runCatching { URI(url.trim()) }.getOrNull()?.takeUnless { it.host.isNullOrEmpty() } ?: return UrlKind.INVALID
    return when (uri.scheme?.lowercase()) {
        "https" -> UrlKind.HTTPS
        "http" -> UrlKind.PLAIN_HTTP
        "tcp" -> if (uri.port > 0 && uri.host.trim('[', ']') in LOOPBACK && agentFolder(url) != null) UrlKind.LOCAL_AGENT else UrlKind.INVALID
        else -> UrlKind.INVALID
    }
}

private val LOOPBACK = setOf("127.0.0.1", "localhost", "::1")

/** A connection to a model outside the device; the local runtime is not one. [name] is what the user calls the service. */
data class RemoteConnection(val id: String, val protocol: RemoteProtocol, val baseUrl: String, val name: String? = null) {
    /** What the screens call the service: the user's name for it, else the company a well-known address belongs to, else its host. */
    val serviceName: String get() = name?.takeIf { it.isNotBlank() } ?: suggestedName(baseUrl)

    companion object {
        fun suggestedName(baseUrl: String): String {
            val host = runCatching { URI(baseUrl.trim()).host }.getOrNull()?.lowercase() ?: return baseUrl.trim()
            return KNOWN.entries.firstOrNull { (domain, _) -> host == domain || host.endsWith(".$domain") }?.value ?: host
        }

        private val KNOWN = mapOf("anthropic.com" to "Anthropic", "openai.com" to "OpenAI", "googleapis.com" to "Google", "openrouter.ai" to "OpenRouter")
    }
}

/**
 * A request field [protocol]s define for how a model thinks and how long it answers, as its API documents it: [path] is
 * dotted (`reasoning.effort` is `{"reasoning": {"effort": …}}`), [number] fields are sent as integers, [flag] fields as
 * true or false, and [values] are the ones the API documents for a choice; a model may take only some of them, and the
 * user may type another.
 */
data class GenerationParameter(
    val path: String,
    val number: Boolean = false,
    val flag: Boolean = false,
    val values: List<String> = if (flag) listOf("false", "true") else emptyList(),
) {
    /** How hard the model thinks, which the chat lets the user switch per question. */
    val effort: Boolean get() = path.endsWith("effort") || path.endsWith("thinkingLevel")

    companion object {
        private val OPENAI_EFFORT = listOf("none", "minimal", "low", "medium", "high", "xhigh")
        private val IMAGE_SIZES = listOf("auto", "1024x1024", "1536x1024", "1024x1536")
        private val ASPECT_RATIOS = listOf("1:1", "2:3", "3:2", "3:4", "4:3", "4:5", "5:4", "9:16", "16:9", "21:9")

        fun of(protocol: RemoteProtocol): List<GenerationParameter> = when (protocol) {
            RemoteProtocol.OPENAI_CHAT -> listOf(
                GenerationParameter("reasoning_effort", values = OPENAI_EFFORT),
                GenerationParameter("max_completion_tokens", number = true),
                // Whether the service keeps the answer on its side; OpenRouter refuses true on Responses.
                GenerationParameter("store", flag = true),
            )
            RemoteProtocol.OPENAI_RESPONSES -> listOf(
                GenerationParameter("reasoning.effort", values = OPENAI_EFFORT),
                GenerationParameter("max_output_tokens", number = true),
                GenerationParameter("store", flag = true),
            )
            RemoteProtocol.ANTHROPIC_MESSAGES -> listOf(
                GenerationParameter("thinking.type", values = listOf("disabled", "enabled", "adaptive")),
                GenerationParameter("thinking.budget_tokens", number = true),
                GenerationParameter("output_config.effort", values = listOf("low", "medium", "high", "xhigh", "max")),
                // Required by the API; the app sends 1,024 unless set, and thinking counts against it.
                GenerationParameter("max_tokens", number = true),
            )
            RemoteProtocol.OPENAI_IMAGES -> listOf(
                GenerationParameter("quality", values = listOf("auto", "low", "medium", "high", "xhigh", "max")),
                GenerationParameter("size", values = IMAGE_SIZES),
            )
            RemoteProtocol.OPENROUTER_IMAGES -> listOf(
                GenerationParameter("quality", values = listOf("auto", "low", "medium", "high")),
                GenerationParameter("size", values = IMAGE_SIZES),
                GenerationParameter("aspect_ratio", values = ASPECT_RATIOS),
            )
            // Gemini 3 and later take a level; the older thinkingBudget is deprecated and cannot go with it.
            RemoteProtocol.GEMINI_CHAT -> listOf(
                GenerationParameter("generationConfig.thinkingConfig.thinkingLevel", values = listOf("minimal", "low", "medium", "high")),
                GenerationParameter("generationConfig.maxOutputTokens", number = true),
            )
            RemoteProtocol.GEMINI_GENERATE_CONTENT -> listOf(
                GenerationParameter("generationConfig.imageConfig.aspectRatio", values = ASPECT_RATIOS),
                GenerationParameter("generationConfig.imageConfig.imageSize", values = listOf("512", "1K", "2K", "4K")),
            )
            else -> emptyList()
        }
    }
}

/**
 * What a public list of models (models.dev) says one model takes: the effort values, the least thinking budget and the
 * longest answer in tokens; null where it says nothing. It only fills in choices; the service has the last word.
 */
data class ModelOptions(val efforts: List<String>? = null, val minBudget: Int? = null, val maxOutput: Int? = null)

/** Looks a model up in a public list of models; null when it is not listed. Throws [RemoteCallException] when the list cannot be read. */
fun interface ModelInfo {
    suspend fun options(baseUrl: String, modelId: String): ModelOptions?
}

/** What a model is for, as a list of models says: answering in text, making vectors, or something else (pictures, speech). */
enum class ModelKind { CHAT, EMBEDDING, OTHER }

/** A model a service or models.dev lists, offered when the user adds one; null where nothing says. */
data class ListedModel(val id: String, val name: String? = null, val kind: ModelKind? = null, val readsImages: Boolean? = null)

/**
 * The models a connection offers, from its own list of models ([endpoint], or the protocol's usual one under the base URL)
 * and from models.dev. Only GETs go out: the service's with its key, models.dev's with nothing of the user's.
 */
fun interface ModelLister {
    suspend fun list(protocol: RemoteProtocol, baseUrl: String, apiKey: String?, endpoint: String?): List<ListedModel>
}

/** The values the user set for [GenerationParameter]s, by model profile id and path; kept apart from the models' rows. */
interface ModelParameters {
    val parameters: Flow<Map<String, Map<String, String>>>

    /** Replaces the values of [profileId]; an empty map sends none, so each model's own defaults apply. */
    suspend fun set(profileId: String, values: Map<String, String>)
}

/** The names the user gave remote connections, by connection id; kept apart from the connections' rows. */
interface ConnectionNames {
    val names: Flow<Map<String, String>>

    /** A blank or null [name] takes the name off, so the suggested one shows again. */
    suspend fun setName(id: String, name: String?)
}

sealed interface EgressDecision {
    data object Allowed : EgressDecision

    /** Nothing is sent, and nothing else is tried in its place (AC-009). */
    data class Denied(val ungranted: Set<EgressPayload>, val blockedAssets: Set<String>) : EgressDecision
}

/** Asked before every request to a remote model; a screen's toggle alone never allows one (ARCHITECTURE §9.3). */
interface EgressPolicy {
    suspend fun authorize(task: TaskType, profileId: String, payloads: Set<EgressPayload>, assetIds: Set<String>): EgressDecision
}

interface EgressGrantStore {
    val connections: Flow<List<RemoteConnection>>

    val grants: Flow<Set<EgressGrant>>

    /** What [profileId]'s connection may get for [task]; empty for a profile with no remote connection. */
    suspend fun granted(profileId: String, task: TaskType): Set<EgressPayload>

    /** Those of [assetIds] the user kept from being sent anywhere (`asset_privacy_rules`). */
    suspend fun blocked(assetIds: Set<String>): Set<String>

    suspend fun set(grant: EgressGrant, allowed: Boolean)
}

/** Remote connections as rows; the key itself is only ever in [CredentialStore], the row holds its reference. */
interface ConnectionStore {
    suspend fun add(id: String, protocol: RemoteProtocol, baseUrl: String, credentialRef: String)

    /** The reference of the removed connection's key; its grants go with it. */
    suspend fun remove(id: String): String?
}

/** Signs the user in to a service in the browser and returns the API key it issues; [open] shows its sign-in page. */
fun interface KeySignIn {
    suspend fun signIn(open: (String) -> Unit): String
}

/** Secrets encrypted with a key the Android Keystore holds, kept out of backups (API-008, PRD §10). */
interface CredentialStore {
    /** Stores [secret] and returns the reference the database keeps instead of it. */
    fun save(secret: String): String

    fun read(ref: String): String?

    fun delete(ref: String)
}

/** Why a remote call failed, as the screens tell the user (API-008, ARCHITECTURE §9.2). */
sealed interface RemoteFailure {
    /** 429: too many requests for now; [retryAfterSeconds] when the server said when to try again. */
    data class RateLimited(val retryAfterSeconds: Long?) : RemoteFailure

    /** 401 and 403: the key was refused. */
    data object Unauthorized : RemoteFailure

    /** The account's usage or spending limit is reached; retrying does not help. */
    data object QuotaExceeded : RemoteFailure

    data object Timeout : RemoteFailure

    /** No answer at all: no network, an unknown host, a refused connection. */
    data object Unreachable : RemoteFailure

    /** Any other status; [message] has its secrets taken out. */
    data class Failed(val status: Int, val message: String) : RemoteFailure
}

/** A remote call that failed; [failure] says why, with no key in it. */
class RemoteCallException(val failure: RemoteFailure) : java.io.IOException(failure.toString())

/** The policy refused a request, so nothing was sent and nothing else was tried (AC-009). */
class EgressDeniedException(val decision: EgressDecision.Denied) : IllegalStateException(decision.toString())

/** What a model was found to do in its connection test; only these are stored (ADR-0032). */
/** [TOOLS]: the model called the sample tool in its test, so it may look the library up itself (ADR-0034). */
/** [OUTPUT_IMAGE]: the model made the sample picture, so it can make images for the user. */
enum class ModelCapability { INPUT_TEXT, INPUT_IMAGE, INPUT_VIDEO, OUTPUT_TEXT, OUTPUT_EMBEDDING, STREAMING, TOOLS, OUTPUT_IMAGE }

/** A model registered on a remote connection, with the capabilities its test confirmed. */
data class RemoteModel(
    val profileId: String,
    val connectionId: String,
    val modelId: String,
    val displayName: String,
    val capabilities: Set<ModelCapability>,
    /** The length of its vectors, for an embedding model; its connection test measured it. */
    val dimension: Int? = null,
    /** The [GenerationParameter] values each request carries, by path; none at first. */
    val parameters: Map<String, String> = emptyMap(),
)

interface RemoteModelStore {
    val models: Flow<List<RemoteModel>>

    suspend fun model(profileId: String): RemoteModel?

    suspend fun connection(id: String): RemoteConnection?

    suspend fun credentialRef(connectionId: String): String?

    suspend fun addModel(model: RemoteModel)

    suspend fun addCapability(profileId: String, capability: ModelCapability) = Unit

    suspend fun removeModel(profileId: String)
}

/** What a connection test found: the capabilities, and for an embedding model the length of its vectors. */
data class ProbedModel(val capabilities: Set<ModelCapability>, val dimension: Int? = null)

/** Sends the app's sample text and image to a model to see what it can do; the user starts it (ADR-0032). */
fun interface CapabilityProbe {
    /** Throws [RemoteCallException] when not even a text answer comes back. */
    suspend fun probe(connection: RemoteConnection, apiKey: String, modelId: String): ProbedModel

    /** Whether the model calls the sample tool; the part of the test a model added before it had one has not had. */
    suspend fun callsTools(connection: RemoteConnection, apiKey: String, modelId: String): Boolean = false
}

/** Opens a remote model as an [AnswerSession]; [authorize] runs before each request and can stop it. */
fun interface RemoteSessions {
    fun open(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend () -> EgressDecision): AnswerSession

    /** The same model with tools (ADR-0034); null when its format has none. */
    fun openTools(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend () -> EgressDecision): ToolSession? = null
}

/** Opens a remote embedding model; [authorize] runs before each request with what it carries and can stop it. */
fun interface RemoteEmbeddingSessions {
    fun open(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend (EgressPayload) -> EgressDecision): EmbeddingSession
}
