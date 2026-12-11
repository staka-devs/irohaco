package dev.irohaco.core.application

import dev.irohaco.core.contracts.CatalogChanges
import dev.irohaco.core.contracts.CatalogStore
import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudFileBytes
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudFile
import dev.irohaco.core.contracts.CloudLibrary
import dev.irohaco.core.contracts.CloudRevokedException
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.CloudStream
import dev.irohaco.core.contracts.FileOperationResult
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.KnownSource
import dev.irohaco.core.contracts.LibrarySettings
import dev.irohaco.core.contracts.MediaFiles
import dev.irohaco.core.contracts.MediaStoreEntry
import dev.irohaco.core.contracts.NewCatalogAsset
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.VolumeState
import dev.irohaco.core.domain.AssetAvailability
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The content URI of a cloud file (ADR-0035): `irohaco-cloud://<volume_id>/<provider_item_id>`. */
object CloudUri {
    const val SCHEME = "irohaco-cloud"

    fun of(volumeId: String, itemId: String) = "$SCHEME://$volumeId/$itemId"

    /** The volume and the item, or null for a URI that is not a cloud file's. */
    fun parse(contentUri: String): Pair<String, String>? {
        val rest = contentUri.removePrefix("$SCHEME://").takeIf { it != contentUri } ?: return null
        val volumeId = rest.substringBefore('/')
        val itemId = rest.substringAfter('/', "")
        return if (volumeId.isEmpty() || itemId.isEmpty()) null else volumeId to itemId
    }
}

/** The one place the tabs show (ADR-0035): this device or one connected account, chosen in a side sheet. */
class ShownSources(private val settings: LibrarySettings, accounts: CloudAccounts) {
    val accounts: Flow<List<CloudAccount>> = accounts.accounts()

    /** The chosen place, or this device once its account is removed. */
    val place: Flow<String> = combine(settings.shownPlace, this.accounts) { place, list ->
        place.takeIf { p -> list.any { it.volumeId == p } } ?: TimelineQuery.DEVICE
    }.distinctUntilChanged()

    /** Every other connected place, for [TimelineQuery.hiddenSources]. */
    val hidden: Flow<Set<String>> = combine(place, this.accounts) { place, list ->
        list.mapTo(mutableSetOf(TimelineQuery.DEVICE)) { it.volumeId } - place
    }.distinctUntilChanged()

    suspend fun setPlace(place: String) = settings.setShownPlace(place)
}

/**
 * Brings each connected account's photos into the catalog, as the device's come from MediaStore (ADR-0035). A file
 * is one source on its account's volume, known by the service's id; one no longer listed is MISSING_CANDIDATE, and
 * an account the network cannot reach goes OFFLINE with its photos.
 */
class SyncCloudCatalog(
    private val accounts: CloudAccounts,
    private val library: CloudLibrary,
    private val store: CatalogStore,
    private val newId: () -> String,
    private val now: () -> Long,
    private val onFailure: (CloudService, IOException) -> Unit = { _, _ -> },
) {
    private val running = Mutex()
    private val lastListedAt = ConcurrentHashMap<String, Long>()

    /** Returns whether a photo is new or changed, for the index of changes; [force] lists again even when recent. */
    suspend operator fun invoke(force: Boolean = false): Boolean = running.withLock {
        var changed = false
        for (account in accounts.accounts().first()) {
            if (account.state == VolumeState.INACCESSIBLE || account.service !in library.services) continue
            if (!force && (lastListedAt[account.volumeId] ?: Long.MIN_VALUE) > now() - RELIST_MS) continue
            changed = sync(account) || changed
        }
        changed
    }

    /**
     * Lists the whole account again only when the service's change log moved since the last listing; the cursor is read
     * before listing, so a change made during the listing is caught next time.
     */
    private suspend fun sync(account: CloudAccount): Boolean {
        val volumeId = account.volumeId
        val known = store.knownSources(volumeId)
        var cursor: String? = null
        val files = try {
            val access = accounts.access(account)
            // A cursor from another way of listing does not say what this one would list.
            val last = store.cloudCursor(volumeId)?.takeIf { it.startsWith(LISTING) }?.removePrefix(LISTING)
            // A change log that cannot be read is no reason to skip the listing, which goes OFFLINE on its own if it must.
            val unchanged = last != null && try {
                !library.changedSince(account.service, access, last)
            } catch (e: IOException) {
                false
            }
            if (unchanged) {
                lastListedAt[volumeId] = now()
                store.apply(CatalogChanges(now(), onlineVolumeIds = setOf(volumeId), availability = reconnected(known)))
                return false
            }
            cursor = try {
                library.cursor(account.service, access)
            } catch (e: IOException) {
                null
            }
            library.photos(account.service, access)
        } catch (e: CloudRevokedException) {
            return false // the account is already INACCESSIBLE
        } catch (e: IOException) {
            onFailure(account.service, e)
            val offline = known.filter { it.availability == AssetAvailability.AVAILABLE }.associate { it.sourceId to AssetAvailability.OFFLINE }
            store.apply(CatalogChanges(now(), offlineVolumeIds = setOf(volumeId), availability = offline))
            return false
        }
        lastListedAt[volumeId] = now()
        val byItem = known.filter { it.providerItemId != null }.associateBy { it.providerItemId!! }
        val entries = files.map { entry(volumeId, it) }
        val newAssets = entries.filter { it.providerItemId !in byItem }
            .map { NewCatalogAsset(discoveryId = newId(), assetId = newId(), sourceId = newId(), volumeId = volumeId, entry = it) }
        val refreshed = entries.mapNotNull { e -> byItem[e.providerItemId]?.let { it.sourceId to e } }.toMap()
        val listed = entries.map { it.providerItemId }.toSet()
        val missing = byItem.values.filter { it.providerItemId !in listed && it.availability != AssetAvailability.MISSING_CANDIDATE }
            .associate { it.sourceId to AssetAvailability.MISSING_CANDIDATE }
        store.apply(
            CatalogChanges(
                now(), onlineVolumeIds = setOf(volumeId), newAssets = newAssets, refreshedSources = refreshed, availability = missing,
                cloudCursors = cursor?.let { mapOf(volumeId to LISTING + it) }.orEmpty(),
            ),
        )
        return newAssets.isNotEmpty()
    }

    /** Photos an unreachable account had taken offline come back as they were, as nothing changed meanwhile. */
    private fun reconnected(known: List<KnownSource>) =
        known.filter { it.availability == AssetAvailability.OFFLINE }.associate { it.sourceId to AssetAvailability.AVAILABLE }

    private fun entry(volumeId: String, file: CloudFile) = MediaStoreEntry(
        mediaStoreId = null,
        kind = if (file.mimeType.startsWith("video/")) MediaKind.VIDEO else MediaKind.IMAGE,
        contentUri = CloudUri.of(volumeId, file.id),
        displayName = file.name,
        relativePath = file.folder,
        mimeType = file.mimeType,
        sizeBytes = file.sizeBytes,
        modifiedAtMs = file.modifiedAtMs,
        takenAtMs = file.takenAtMs ?: file.modifiedAtMs,
        durationMs = file.durationMs,
        providerItemId = file.id,
    )

    private companion object {
        const val RELIST_MS = 10 * 60_000L

        /** Raise it when the listing changes what it lists, so every account is listed again once. */
        const val LISTING = "2:" // 2: videos too
    }
}

/** Reads a cloud file's small copy and original by its content URI, for the screens and the index, and trashes it (ADR-0035). */
class CloudMedia(private val accounts: CloudAccounts, private val library: CloudLibrary, private val now: () -> Long) : CloudFileBytes {
    private class Held(val account: CloudAccount, val access: CloudAccess, val atMs: Long)

    // Each grid cell asks for a token; reading it from the Keystore every time is slow.
    private val held = ConcurrentHashMap<String, Held>()

    suspend fun thumbnail(contentUri: String, sidePx: Int): ByteArray = read(contentUri) { account, access, id ->
        library.thumbnail(account.service, access, id, sidePx)
    }

    override suspend fun original(contentUri: String): ByteArray = read(contentUri) { account, access, id ->
        library.original(account.service, access, id)
    }

    override suspend fun version(contentUri: String): String? = read(contentUri) { account, access, id ->
        library.version(account.service, access, id)
    }

    override suspend fun replace(contentUri: String, bytes: ByteArray, version: String): String? = read(contentUri) { account, access, id ->
        library.replace(account.service, access, id, bytes, version)
    }

    suspend fun stream(contentUri: String): CloudStream = read(contentUri) { account, access, id ->
        library.stream(account.service, access, id)
    }

    /** Moves each file to its service's trash, stopping at the first that fails; the caller lists the accounts again. */
    suspend fun trash(contentUris: List<String>) = contentUris.forEach { uri ->
        read(uri) { account, access, id -> library.trash(account.service, access, id) }
    }

    /** Gives the file [name] at its service; false when another file in its folder has it. */
    suspend fun rename(contentUri: String, name: String): Boolean = read(contentUri) { account, access, id ->
        library.rename(account.service, access, id, name)
    }

    suspend fun move(contentUri: String, folder: String): Boolean = read(contentUri) { account, access, id ->
        library.move(account.service, access, id, folder)
    }

    suspend fun copy(contentUri: String, folder: String): Boolean = read(contentUri) { account, access, id ->
        library.copy(account.service, access, id, folder)
    }

    private suspend fun <T> read(contentUri: String, block: suspend (CloudAccount, CloudAccess, String) -> T): T {
        val (volumeId, itemId) = CloudUri.parse(contentUri) ?: throw IllegalArgumentException("Not a cloud file: $contentUri")
        val cached = held[volumeId]?.takeIf { it.atMs > now() - HOLD_MS }
        val current = cached ?: run {
            val account = accounts.accounts().first().firstOrNull { it.volumeId == volumeId } ?: throw IOException("No account for $contentUri")
            Held(account, accounts.access(account), now()).also { held[volumeId] = it }
        }
        return block(current.account, current.access, itemId)
    }

    private companion object {
        // Shorter than any service's access token lives (Google ドライブ's is taken as 30 minutes).
        const val HOLD_MS = 5 * 60_000L
    }
}

/**
 * The device's files through [device], and cloud files moved, copied and renamed at their service, within their
 * account (ADR-0035). [name] reads a cloud file's name from the catalog, [folders] an account's folders, and
 * [changed] lists the accounts again so a change shows.
 */
class CloudAwareMediaFiles(
    private val device: MediaFiles,
    private val cloud: CloudMedia,
    private val name: suspend (contentUri: String) -> String?,
    private val folders: suspend (volumeId: String) -> List<String>,
    private val changed: suspend () -> Unit,
) : MediaFiles {
    override suspend fun folders() = device.folders()

    /** An account's own folders when all are in it; none when they are spread over places, as one move cannot take them. */
    override suspend fun folders(contentUris: List<String>): List<String> {
        val volumes = contentUris.map { CloudUri.parse(it)?.first }.toSet()
        return when {
            volumes == setOf(null) || volumes.isEmpty() -> device.folders()
            volumes.size == 1 -> folders.invoke(volumes.single()!!)
            else -> emptyList()
        }
    }

    override suspend fun name(contentUri: String) = if (CloudUri.parse(contentUri) != null) name.invoke(contentUri) else device.name(contentUri)

    override suspend fun move(contentUri: String, folder: String) =
        if (CloudUri.parse(contentUri) != null) inCloud { cloud.move(contentUri, folder) } else device.move(contentUri, folder)

    override suspend fun copy(contentUri: String, folder: String) =
        if (CloudUri.parse(contentUri) != null) inCloud { cloud.copy(contentUri, folder) } else device.copy(contentUri, folder)

    override suspend fun rename(contentUri: String, fileName: String) =
        if (CloudUri.parse(contentUri) != null) inCloud { cloud.rename(contentUri, fileName) } else device.rename(contentUri, fileName)

    private suspend fun inCloud(action: suspend () -> Boolean): FileOperationResult = try {
        if (action()) FileOperationResult.DONE.also { changed() } else FileOperationResult.NAME_TAKEN
    } catch (e: IOException) {
        FileOperationResult.FAILED
    }
}

/** Reads cloud photos for the index from the service's small copy, and the device's as before (ADR-0035). */
class CloudIndexImageReader(private val device: IndexImageReader, private val cloud: CloudMedia) : IndexImageReader {
    override suspend fun read(contentUri: String): ByteArray =
        if (CloudUri.parse(contentUri) != null) cloud.thumbnail(contentUri, INDEX_SIDE_PX) else device.read(contentUri)

    override suspend fun readFrame(contentUri: String, timestampMs: Long): ByteArray = device.readFrame(contentUri, timestampMs)

    private companion object {
        // ADR-0035: the index reads a small copy of 768 px or more.
        const val INDEX_SIDE_PX = 1024
    }
}
