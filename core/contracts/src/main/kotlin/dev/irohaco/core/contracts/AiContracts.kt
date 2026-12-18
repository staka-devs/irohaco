package dev.irohaco.core.contracts

import kotlinx.coroutines.flow.Flow

/** Where the local embedding model stands (ARCHITECTURE §10.1). */
enum class ModelState { NOT_INSTALLED, READY, LOADING, LOADED, FAILED }

/** Who asks for inference; when several wait, the earlier entry goes first (ARCHITECTURE §10.1). */
enum class AiPriority { USER_SEARCH, RAG, INTERACTIVE_EDIT, BACKGROUND_INDEX }

/** Local backends only; nothing falls back to a remote service (MOD-003). */
enum class AiBackend { GPU, CPU }

/** The installed embedding model's file, or null while none is installed (M2-02 manages it). */
fun interface ModelLocator {
    suspend fun embeddingModel(): String?
}

/** A loaded embedding engine. Only one is kept at a time; closing it frees its memory. */
interface EmbeddingSession : AutoCloseable {
    val backend: AiBackend

    fun embedText(text: String): FloatArray

    fun embedImage(bytes: ByteArray): FloatArray
}

/** Loads a model on one backend; throws when that backend cannot run it. */
fun interface EmbeddingRuntime {
    fun load(modelPath: String, backend: AiBackend): EmbeddingSession
}

class ModelNotInstalledException : IllegalStateException("No embedding model is installed")

class ModelLoadException(cause: Throwable?) : IllegalStateException("The embedding model failed to load on the chosen backend", cause)

/** Whether the GPU ran [modelPath], found in a separate process so a driver crash leaves the app running (#169). */
data class GpuCheck(val modelPath: String, val works: Boolean)

/** The backend the user chose and what the GPU check found. */
interface AiSettings {
    /** Null until the user chooses; the GPU is then used where it works. */
    val backend: Flow<AiBackend?>

    suspend fun setBackend(backend: AiBackend)

    /** The last check, for one model file; null before any. */
    val gpuCheck: Flow<GpuCheck?>

    suspend fun setGpuCheck(check: GpuCheck)
}

/** The model the user picked to answer questions (RAG-001); null until they pick one. */
interface AnswerModelSettings {
    val answerModel: Flow<String?>

    suspend fun setAnswerModel(id: String)
}

/** The remote model the user picked to index photos with; null for the model on this device. */
interface EmbeddingModelSettings {
    val embeddingModel: Flow<String?>

    suspend fun setEmbeddingModel(id: String?)
}

/** A loaded model that answers from images and text on this device (RAG-001). */
interface AnswerSession : AutoCloseable {
    /**
     * One question in a fresh conversation, so an earlier question cannot leak into this answer. [onText]
     * gets the reply so far each time it grows; the whole reply is returned at the end. [think] false asks a
     * model that can think to answer at once, for short replies such as reading a question.
     */
    suspend fun answer(instruction: String, images: List<ByteArray>, question: String, think: Boolean = true, onText: (String) -> Unit = {}): String

    /** One step of a conversation with [tools], from [messages] so far, as [ToolSession.step]; only a model that calls tools has it. */
    suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply =
        throw UnsupportedOperationException("This model does not call tools")

    /** Runs one tiny turn, so the first real question does not wait for the runtime to set itself up. */
    suspend fun warm()
}

/** Loads an answer model; throws when [backend] cannot run it. */
fun interface AnswerRuntime {
    fun load(modelPath: String, backend: AiBackend): AnswerSession
}

/** A model the app can fetch and check (MOD-002); its URL points at one fixed revision. */
/** [tools]: the model calls tools, so it looks the library up itself (ADR-0034). */
data class ModelArtifact(val id: String, val displayName: String, val url: String, val sizeBytes: Long, val sha256: String, val tools: Boolean = false)

/** Where one model stands on this device (M2-02). */
sealed interface ModelInstallState {
    data object NotInstalled : ModelInstallState

    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : ModelInstallState

    /** Stopped by the user or by the system with part of the file kept; a download resumes from there. */
    data class Paused(val downloadedBytes: Long, val totalBytes: Long) : ModelInstallState

    data object Verifying : ModelInstallState

    data class Installed(val path: String) : ModelInstallState

    data class Failed(val reason: Reason) : ModelInstallState {
        enum class Reason { DOWNLOAD, DIGEST_MISMATCH, UNKNOWN_MODEL, STORAGE }
    }
}

/** Model files in the app's own storage. Paths are plain file paths. */
interface ModelStorage {
    /** The checked file of [id], or null while it is not installed. */
    fun installed(id: String): String?

    /** Where a download of [id] lands before it is checked. */
    fun partial(id: String): String

    /** How much of [id]'s download is kept, 0 when none. */
    fun partialBytes(id: String): Long

    /** Copies a file the user picked into storage, unchecked, and returns its path. */
    suspend fun copyIn(sourceUri: String): String

    suspend fun sha256(path: String): String

    /** Moves a checked file into place as [id]'s model and returns the new path. */
    suspend fun promote(path: String, id: String): String

    suspend fun discard(path: String)

    suspend fun delete(id: String)
}

/** Fetches a model file over HTTPS (MOD-002). */
interface ModelDownloader {
    /**
     * Appends to [destination] from its current length until the whole file is there, so a paused or
     * dropped download resumes; [onProgress] gets the bytes so far and the total. Cancelling leaves the
     * part already written. Throws [java.io.IOException] when the network or the server fails.
     */
    suspend fun fetch(artifact: ModelArtifact, destination: String, onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit)
}

/** The models that indexes and searches refer to (`model_profiles`). */
fun interface ModelProfiles {
    suspend fun register(artifact: ModelArtifact)
}

/** How the user marked a model: a fill color as ARGB, and a small picture in place of the letter. */
class ModelMarkStyle(val color: Long? = null, val image: ByteArray? = null)

/** The marks the user set for models, by model or profile id (installed or at a service). */
interface ModelMarks {
    val marks: Flow<Map<String, ModelMarkStyle>>

    suspend fun setColor(id: String, color: Long?)

    /** Reads the picture at [uri], made small; null takes the picture off. */
    suspend fun setImage(id: String, uri: String?)
}

/** A tool a model may call while it answers (ADR-0034); [schema] is the JSON Schema of its arguments. */
data class AgentTool(val name: String, val description: String, val schema: String)

/** One call a model made, its JSON arguments read into strings, numbers, booleans and lists; [id] pairs it with its result. */
data class ToolCall(val id: String, val name: String, val arguments: Map<String, Any?>)

/** What a tool gave back, with the images it shows the model. */
data class ToolResult(val callId: String, val name: String, val text: String, val images: List<ByteArray> = emptyList())

/** The conversation a model with tools is given again on each step. */
sealed interface AgentMessage {
    data class Question(val text: String) : AgentMessage

    /** What the model replied: its text and the tools it called; [raw] is the reply as the API wrote it, sent back as is. */
    data class Reply(val text: String, val calls: List<ToolCall>, val raw: String) : AgentMessage

    data class Results(val results: List<ToolResult>) : AgentMessage
}

/** A model that can call tools: each step sends the whole conversation and returns the model's next reply. */
interface ToolSession : AutoCloseable {
    suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply

    /** Lets go of what the question held open, such as an agent's connection; a web API holds nothing. */
    override fun close() = Unit
}
