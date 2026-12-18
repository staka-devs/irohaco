package dev.irohaco.core.contracts

import kotlinx.coroutines.flow.Flow

/** The images a model made, with any words it sent alongside them. */
class MadeImages(val images: List<ByteArray>, val text: String? = null)

/** A remote model that makes images from words, or changes the images it is given; nothing runs on this device. */
fun interface ImageSession {
    /**
     * Makes images from [prompt], changing [sources] when any are given. Throws [EgressDeniedException] when the policy
     * refuses and [RemoteCallException] when the service fails; nothing else is tried in its place (AC-009).
     */
    suspend fun make(prompt: String, sources: List<ByteArray>): MadeImages
}

/** Opens a remote image model; [authorize] runs before each request and can stop it. */
fun interface RemoteImageSessions {
    fun open(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend () -> EgressDecision): ImageSession
}

/** The remote model the user picked to make images; null until they pick one. */
interface ImageModelSettings {
    val imageModel: Flow<String?>

    suspend fun setImageModel(id: String)
}

/** Writes a made image where photo apps find it; returns its content URI. Only the user's tap on "Save" calls it. */
fun interface ImageSaver {
    suspend fun save(bytes: ByteArray): String
}
