package dev.irohaco.core.application

import dev.irohaco.core.contracts.ConnectionNames
import dev.irohaco.core.contracts.CredentialStore
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.EgressPolicy
import dev.irohaco.core.contracts.ImageModelSettings
import dev.irohaco.core.contracts.ImageSaver
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.ModelCapability
import dev.irohaco.core.contracts.ModelParameters
import dev.irohaco.core.contracts.RemoteImageSessions
import dev.irohaco.core.contracts.RemoteModel
import dev.irohaco.core.contracts.RemoteModelStore
import dev.irohaco.core.contracts.TaskType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

/**
 * Makes images with the remote model the user picked, or changes one of their photos with it (ADR-0032). Each request is
 * checked for exactly what it carries: the words for a new image, the words and the photo for a change. The photo goes
 * shrunk and re-encoded, so its location stays on the device. A made image stays in the app until the user saves it.
 */
class MakeImages(
    private val store: RemoteModelStore,
    private val credentials: CredentialStore,
    private val sessions: RemoteImageSessions,
    private val policy: EgressPolicy,
    private val settings: ImageModelSettings,
    /** Reads the photo to change, shrunk and without its metadata. */
    private val sources: IndexImageReader,
    private val saver: ImageSaver,
    private val names: ConnectionNames? = null,
    private val parameters: ModelParameters? = null,
) {
    /** The models whose connection test made the sample picture. */
    val models: Flow<List<RemoteModel>> = store.models.map { list -> list.filter { ModelCapability.OUTPUT_IMAGE in it.capabilities } }

    /** The model in use: the picked one while it is registered, else the first one; null without any. */
    val chosen: Flow<String?> = combine(settings.imageModel, models) { picked, list ->
        picked?.takeIf { id -> list.any { it.profileId == id } } ?: list.firstOrNull()?.profileId
    }

    /** The models to switch between where images are made, each with its service's name. */
    val choices: Flow<AnswerChoices> = combine(models, chosen, names?.names ?: flowOf(emptyMap())) { list, current, named ->
        Triple(list, current, named)
    }.map { (list, current, named) ->
        AnswerChoices(list.map { AnswerChoice(it.profileId, it.displayName, store.connection(it.connectionId)?.copy(name = named[it.connectionId])?.serviceName) }, current)
    }

    suspend fun choose(id: String) = settings.setImageModel(id)

    /** What to change. */
    sealed interface Source {
        /** One of the user's photos: [contentUri] is read, and [assetId] is checked against the photos the user keeps from being sent. */
        data class Photo(val assetId: String, val contentUri: String) : Source

        /** An image a model made here; it belongs to no photo and carries no location, so it goes as it came. */
        class Made(val bytes: ByteArray) : Source
    }

    sealed interface Result {
        class Made(val images: List<ByteArray>, val text: String?, val model: String) : Result

        /** No model can make images; the settings add one. */
        data object NoModel : Result

        /** The model in use makes new images but cannot change a photo. */
        class CannotEdit(val model: String) : Result

        /** Asked once per model in a run, naming what goes to whom (ADR-0032). */
        class NeedsConsent(val model: String, val service: String, val payloads: Set<EgressPayload>, val agree: () -> Unit) : Result

        class Failed(val cause: Exception) : Result
    }

    private val consented = ConcurrentHashMap.newKeySet<String>()

    /** Makes images from [prompt], changing [source] when one is given. */
    suspend fun make(prompt: String, source: Source?): Result {
        require(prompt.isNotBlank()) { "No words to make an image from" }
        val model = chosen.first()?.let { store.model(it) } ?: return Result.NoModel
        if (source != null && ModelCapability.INPUT_IMAGE !in model.capabilities) return Result.CannotEdit(model.displayName)
        val connection = store.connection(model.connectionId) ?: return Result.NoModel
        val task = if (source == null) TaskType.IMAGE_GENERATE else TaskType.IMAGE_EDIT
        val payloads = ManageEgress.offered.getValue(task).toSet()
        val assets = setOfNotNull((source as? Source.Photo)?.assetId)
        if (model.profileId !in consented) {
            val service = connection.copy(name = names?.names?.first()?.get(connection.id)).serviceName
            return Result.NeedsConsent(model.displayName, service, payloads) { consented += model.profileId }
        }
        return try {
            val authorize = suspend { policy.authorize(task, model.profileId, payloads, assets) }
            val decision = authorize()
            if (decision is EgressDecision.Denied) return Result.Failed(EgressDeniedException(decision))
            val key = checkNotNull(store.credentialRef(connection.id)?.let(credentials::read)) { "The API key is gone" }
            val values = parameters?.parameters?.first()?.get(model.profileId).orEmpty()
            val pictures = when (source) {
                null -> emptyList()
                is Source.Photo -> listOf(sources.read(source.contentUri))
                is Source.Made -> listOf(source.bytes)
            }
            val made = sessions.open(connection, key, model.copy(parameters = values), authorize).make(prompt.trim(), pictures)
            // A model that declines says why in words; with neither, there is nothing to show.
            check(made.images.isNotEmpty() || !made.text.isNullOrBlank()) { "The model sent back no image" }
            Result.Made(made.images, made.text?.takeIf { it.isNotBlank() }, model.displayName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Failed(e)
        }
    }

    /** Writes [image] to the photo library; returns its content URI. */
    suspend fun save(image: ByteArray): String = saver.save(image)
}
