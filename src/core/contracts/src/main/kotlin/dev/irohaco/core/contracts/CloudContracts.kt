package dev.irohaco.core.contracts

import java.net.URLDecoder
import java.net.URI
import kotlinx.coroutines.flow.Flow

/** A cloud storage whose photos the app lists, reads and changes only when the user asks (ADR-0035); the name is storage_volumes.volume_kind. */
enum class CloudService { PCLOUD, GOOGLE_DRIVE, DROPBOX, ONEDRIVE }

/** storage_volumes.state. */
enum class VolumeState { ONLINE, OFFLINE, INACCESSIBLE }

/** One connected account, which is one storage volume (ADR-0035). */
data class CloudAccount(val volumeId: String, val service: CloudService, val name: String, val state: VolumeState)

interface CloudAccountStore {
    fun accounts(): Flow<List<CloudAccount>>

    /**
     * Adds the account the service knows as [accountKey], or brings it back ONLINE when it was connected before, so
     * its photos and notes come back with it. Returns its volume id; [newVolumeId] is used only for a new account.
     */
    suspend fun connect(service: CloudService, accountKey: String, name: String, newVolumeId: String): String

    /** The volume and its sources become INACCESSIBLE; their rows and notes stay (ADR-0035). */
    suspend fun markInaccessible(volumeId: String)
}

/** What a finished sign-in gives: who the account is, and the tokens to keep, in the authenticator's own form. */
class CloudGrant(val accountKey: String, val name: String, val token: String)

/** A usable access token, and the stored tokens to keep after it (a refresh can replace the refresh token). */
class CloudAccess(val accessToken: String, val token: String, val apiHost: String? = null)

/** The service no longer accepts the stored tokens, such as after the user revoked the app's access. */
class CloudRevokedException : Exception("The service revoked the app's access")

/** The OAuth exchange with each service (ADR-0035). */
interface CloudAuthenticator {
    /** The services this build can sign in to. */
    val services: Set<CloudService>

    /** The sign-in page to open; [codeChallenge] is the S256 PKCE challenge, which a service without PKCE ignores. Google ドライブ has no page: it signs in on the system's own screen. */
    fun authorizationUrl(service: CloudService, state: String, codeChallenge: String): String

    /** Finishes a sign-in from the redirect's parameters, from its query and fragment both; for Google ドライブ, `access_token` is the token the system's screen gave. */
    suspend fun finish(service: CloudService, redirect: Map<String, String>, codeVerifier: String): CloudGrant

    /** An access token from the stored [token], refreshed when it has run out; throws [CloudRevokedException]. */
    suspend fun access(service: CloudService, token: String): CloudAccess
}

/** A photo in a cloud account, as the service lists it; [folder] is its folder's path, when the service gives one. */
data class CloudFile(
    val id: String,
    val name: String,
    val folder: String?,
    val mimeType: String,
    val sizeBytes: Long,
    val modifiedAtMs: Long?,
    val takenAtMs: Long?,
    /** A video's length, when the service gives it. */
    val durationMs: Long? = null,
)

/** Where a player reads a cloud video from, with the headers the service wants (ADR-0035). */
/** A cloud photo's bytes, read and replaced at its service, for writing edits into it (ADR-0035). */
interface CloudFileBytes {
    suspend fun original(contentUri: String): ByteArray

    /** null where the app does not replace the file. */
    suspend fun version(contentUri: String): String?

    /** As [CloudLibrary.replace]. */
    suspend fun replace(contentUri: String, bytes: ByteArray, version: String): String?
}

class CloudStream(val url: String, val headers: Map<String, String> = emptyMap())

/** Lists and reads each service's photos (ADR-0035); a call that cannot reach the service throws an IOException. */
interface CloudLibrary {
    /** The services this can list. */
    val services: Set<CloudService>

    suspend fun photos(service: CloudService, access: CloudAccess): List<CloudFile>

    /** The account's place in the service's change log now, or null when this cannot read one. */
    suspend fun cursor(service: CloudService, access: CloudAccess): String? = null

    /** Whether anything in the account changed after [cursor]; a cursor the service no longer knows counts as a change. */
    suspend fun changedSince(service: CloudService, access: CloudAccess, cursor: String): Boolean = true

    /** The service's own small copy, about [sidePx] on its longer side. */
    suspend fun thumbnail(service: CloudService, access: CloudAccess, id: String, sidePx: Int): ByteArray

    suspend fun original(service: CloudService, access: CloudAccess, id: String): ByteArray

    /** The file's content version, to tell a change made meanwhile; null where the app does not replace files there. */
    suspend fun version(service: CloudService, access: CloudAccess, id: String): String? = null

    /**
     * Puts [bytes] in place of the file while it is still at [version], keeping its id, and gives the new version;
     * null when it changed meanwhile and nothing was written.
     */
    suspend fun replace(service: CloudService, access: CloudAccess, id: String, bytes: ByteArray, version: String): String? =
        throw UnsupportedOperationException()

    /** A link a player can read a video from piece by piece, without downloading it whole first. */
    suspend fun stream(service: CloudService, access: CloudAccess, id: String): CloudStream

    /** Moves the file to the service's own trash, from which the user can restore it there. */
    suspend fun trash(service: CloudService, access: CloudAccess, id: String)

    /** Gives the file [name], in the folder it is in; false when another file there has that name. */
    suspend fun rename(service: CloudService, access: CloudAccess, id: String, name: String): Boolean

    /**
     * Moves the file into [folder], a path such as `Photos/Trip/` (empty for the top), making the folders it lacks;
     * false when a file there has its name. Nothing is overwritten.
     */
    suspend fun move(service: CloudService, access: CloudAccess, id: String, folder: String): Boolean

    /** Copies the file into [folder] as [move] does; the copy is a new file, which the next listing finds. */
    suspend fun copy(service: CloudService, access: CloudAccess, id: String, folder: String): Boolean
}

/** The tokens of each account, kept encrypted and out of backups (ADR-0035, ARCHITECTURE §9.2). */
interface CloudTokenStore {
    fun put(ref: String, secret: String)
    fun read(ref: String): String?
    fun delete(ref: String)
}

/**
 * Google フォト's Picker API (ADR-0035): the user picks photos in Google フォト, and the app downloads them. Calls that
 * cannot reach the service throw an IOException.
 */
interface PhotosPicker {
    class Session(val id: String, val pickerUri: String, val pollMs: Long, val timeoutMs: Long)

    class Picked(val id: String, val fileName: String, val mimeType: String, val video: Boolean, val baseUrl: String)

    suspend fun start(token: String): Session

    /** Whether the user has finished picking. */
    suspend fun picked(token: String, sessionId: String): Boolean

    suspend fun items(token: String, sessionId: String): List<Picked>

    /** Writes the file's bytes to [to]; photos come without their location, as the API gives them. */
    suspend fun download(token: String, item: Picked, to: java.io.File)

    /** Ends the session, so the service does not hold it. */
    suspend fun end(token: String, sessionId: String)
}

enum class SaveResult { SAVED, ALREADY_THERE, FAILED }

/** Puts a new file into the device's shared library, where the next sync finds it. */
fun interface MediaSaver {
    /** [ALREADY_THERE][SaveResult.ALREADY_THERE] when the folder has a file of that name and size. */
    suspend fun save(folder: String, fileName: String, mimeType: String, file: java.io.File): SaveResult
}

/** The parameters of a redirect, from its query and its fragment (pCloud's token comes in the fragment). */
fun redirectParams(redirect: String): Map<String, String> {
    val uri = runCatching { URI(redirect) }.getOrNull() ?: return emptyMap()
    return listOfNotNull(uri.rawQuery, uri.rawFragment)
        .flatMap { it.split('&') }
        .filter { '=' in it }
        .associate { pair -> pair.substringBefore('=').decode() to pair.substringAfter('=').decode() }
}

private fun String.decode() = URLDecoder.decode(this, Charsets.UTF_8)
