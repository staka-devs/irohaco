package dev.irohaco.core.application

import dev.irohaco.core.contracts.CatalogChanges
import dev.irohaco.core.contracts.CatalogStore
import dev.irohaco.core.contracts.CatalogVolume
import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudAccountStore
import dev.irohaco.core.contracts.CloudAuthenticator
import dev.irohaco.core.contracts.CloudFile
import dev.irohaco.core.contracts.CloudGrant
import dev.irohaco.core.contracts.CloudLibrary
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.CloudStream
import dev.irohaco.core.contracts.CloudTokenStore
import dev.irohaco.core.contracts.FileOperationResult
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.KnownSource
import dev.irohaco.core.contracts.LibraryLayout
import dev.irohaco.core.contracts.LibrarySettings
import dev.irohaco.core.contracts.MediaFiles
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.VolumeState
import dev.irohaco.core.domain.AssetAvailability
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudCatalogTest {
    private val library = FakeLibrary()
    private val store = FakeCatalog()
    private var clock = 0L
    private var ids = 0
    private val accounts = CloudAccounts(FakeAccounts(), FakeAuth(), FakeTokens(), newId = { "unused" })
    private val sync = SyncCloudCatalog(accounts, library, store, newId = { "id${ids++}" }, now = { clock })

    @Test
    fun `listed photos become sources, seen again they refresh, and one no longer listed is missing`() = runTest {
        library.files = listOf(file("a"), file("b"))
        assertTrue(sync())
        val added = store.applied.single().newAssets
        assertEquals(listOf("irohaco-cloud://v1/a", "irohaco-cloud://v1/b"), added.map { it.entry.contentUri })
        assertEquals(listOf("a", "b"), added.map { it.entry.providerItemId })
        assertNull(added.first().entry.mediaStoreId)
        assertEquals(5L, added.first().entry.takenAtMs) // no capture time: the modified time stands in
        store.known = added.map { KnownSource(it.sourceId, null, MediaKind.IMAGE, AssetAvailability.AVAILABLE, it.entry.providerItemId) }

        library.files = listOf(file("a"))
        library.log++
        assertFalse(sync(force = true))
        val second = store.applied.last()
        assertEquals(listOf("a"), second.refreshedSources.values.map { it.providerItemId })
        assertEquals(mapOf(added[1].sourceId to AssetAvailability.MISSING_CANDIDATE), second.availability)
    }

    @Test
    fun `a cloud video is a video with the length the service gave`() = runTest {
        library.files = listOf(CloudFile("m", "m.mp4", null, "video/mp4", 10, modifiedAtMs = 5, takenAtMs = null, durationMs = 3000))
        sync()
        val entry = store.applied.single().newAssets.single().entry
        assertEquals(MediaKind.VIDEO, entry.kind)
        assertEquals(3000L, entry.durationMs)
    }

    @Test
    fun `an account out of reach goes offline with its photos`() = runTest {
        store.known = listOf(KnownSource("s1", null, MediaKind.IMAGE, AssetAvailability.AVAILABLE, "a"))
        library.failing = true

        assertFalse(sync())

        assertEquals(setOf("v1"), store.applied.single().offlineVolumeIds)
        assertEquals(mapOf("s1" to AssetAvailability.OFFLINE), store.applied.single().availability)
    }

    @Test
    fun `an account listed a moment ago waits unless asked`() = runTest {
        sync()
        clock += 60_000
        sync()
        assertEquals(1, store.applied.size)
        sync(force = true)
        assertEquals(2, store.applied.size)
    }

    @Test
    fun `an account is listed again only when its change log moved, and its offline photos come back`() = runTest {
        library.files = listOf(file("a"))
        sync()
        assertEquals(mapOf("v1" to "2:c0"), store.applied.single().cloudCursors)

        store.known = listOf(KnownSource("s1", null, MediaKind.IMAGE, AssetAvailability.OFFLINE, "a"))
        sync(force = true)
        assertEquals(1, library.lists)
        assertEquals(setOf("v1"), store.applied.last().onlineVolumeIds)
        assertEquals(mapOf("s1" to AssetAvailability.AVAILABLE), store.applied.last().availability)

        library.log++
        sync(force = true)
        assertEquals(2, library.lists)
        assertEquals(mapOf("v1" to "2:c1"), store.applied.last().cloudCursors)
    }

    @Test
    fun `the index reads a cloud photo's small copy and a device photo as before`() = runTest {
        val reader = CloudIndexImageReader(DeviceReader(), CloudMedia(accounts, library, now = { clock }))

        assertEquals("thumb a 1024", reader.read("irohaco-cloud://v1/a").decodeToString())
        assertEquals("device", reader.read("content://media/external/images/media/1").decodeToString())
        assertNull(CloudUri.parse("irohaco-cloud://v1"))
    }

    @Test
    fun `a cloud file is renamed at its service and the accounts listed again, and a device file through the device`() = runTest {
        library.files = listOf(file("a"), file("b"))
        var listed = 0
        val device = object : MediaFiles {
            val renamed = mutableListOf<String>()
            override suspend fun folders() = emptyList<String>()
            override suspend fun name(contentUri: String) = "device.jpg"
            override suspend fun move(contentUri: String, folder: String) = FileOperationResult.DONE
            override suspend fun copy(contentUri: String, folder: String) = FileOperationResult.DONE
            override suspend fun rename(contentUri: String, fileName: String) = FileOperationResult.DONE.also { renamed += fileName }
        }
        val files = CloudAwareMediaFiles(device, CloudMedia(accounts, library, now = { clock }), name = { "a.jpg" }, folders = { listOf("$it/Trip/") }, changed = { listed++ })

        assertEquals("a.jpg", files.name("irohaco-cloud://v1/a"))
        assertEquals(FileOperationResult.DONE, files.rename("irohaco-cloud://v1/a", "sea.jpg"))
        assertEquals(listOf("sea.jpg", "b.jpg"), library.files.map { it.name })
        assertEquals(1, listed)
        assertEquals(FileOperationResult.NAME_TAKEN, files.rename("irohaco-cloud://v1/a", "b.jpg"))
        library.failing = true
        assertEquals(FileOperationResult.FAILED, files.rename("irohaco-cloud://v1/a", "c.jpg"))
        library.failing = false
        assertEquals(FileOperationResult.DONE, files.move("irohaco-cloud://v1/a", "Trip/"))
        assertEquals(FileOperationResult.DONE, files.copy("irohaco-cloud://v1/b", "Trip/"))
        assertEquals(listOf("Trip/", "/Photos", "Trip/"), library.files.map { it.folder })
        assertEquals(3, listed)
        // One account's folders for its files; none for files spread over places.
        assertEquals(listOf("v1/Trip/"), files.folders(listOf("irohaco-cloud://v1/a")))
        assertEquals(emptyList(), files.folders(listOf("irohaco-cloud://v1/a", "content://media/external/images/media/1")))

        assertEquals(FileOperationResult.DONE, files.rename("content://media/external/images/media/1", "d.jpg"))
        assertEquals(listOf("d.jpg"), device.renamed)
    }

    @Test
    fun `one place is shown and every other hidden, and a removed account falls back to this device`() = runTest {
        val stored = MutableStateFlow("v1")
        val shown = ShownSources(Settings(stored), accounts)

        assertEquals("v1", shown.place.first())
        assertEquals(setOf(TimelineQuery.DEVICE), shown.hidden.first())
        stored.value = "gone"
        assertEquals(TimelineQuery.DEVICE, shown.place.first())
        assertEquals(setOf("v1"), shown.hidden.first())
    }

    private class Settings(private val stored: MutableStateFlow<String>) : LibrarySettings {
        override val excludedFolders = emptyFlow<Set<FolderRef>>()
        override suspend fun setExcluded(folder: FolderRef, excluded: Boolean) = Unit
        override val pinnedFolders = emptyFlow<List<FolderRef>>()
        override suspend fun setPinnedFolders(folders: List<FolderRef>) = Unit
        override val libraryLayout = emptyFlow<LibraryLayout>()
        override suspend fun setLibraryLayout(layout: LibraryLayout) = Unit
        override val shownPlace: Flow<String> = stored
        override suspend fun setShownPlace(place: String) { stored.value = place }
    }

    private fun file(id: String) = CloudFile(id, "$id.jpg", "/Photos", "image/jpeg", 10, modifiedAtMs = 5, takenAtMs = null)

    private class FakeLibrary : CloudLibrary {
        var files = emptyList<CloudFile>()
        var failing = false
        var log = 0
        var lists = 0
        override val services = setOf(CloudService.DROPBOX)

        override suspend fun cursor(service: CloudService, access: CloudAccess) = "c$log"

        override suspend fun changedSince(service: CloudService, access: CloudAccess, cursor: String) = cursor != "c$log"

        override suspend fun photos(service: CloudService, access: CloudAccess): List<CloudFile> {
            if (failing) throw IOException("offline")
            lists++
            return files
        }

        override suspend fun thumbnail(service: CloudService, access: CloudAccess, id: String, sidePx: Int) = "thumb $id $sidePx".toByteArray()

        override suspend fun original(service: CloudService, access: CloudAccess, id: String) = "original $id".toByteArray()

        override suspend fun stream(service: CloudService, access: CloudAccess, id: String) = CloudStream("https://stream/$id")

        override suspend fun trash(service: CloudService, access: CloudAccess, id: String) {
            files = files.filter { it.id != id }
        }

        override suspend fun rename(service: CloudService, access: CloudAccess, id: String, name: String): Boolean {
            if (failing) throw IOException("offline")
            if (files.any { it.name == name }) return false
            files = files.map { if (it.id == id) it.copy(name = name) else it }
            return true
        }

        override suspend fun move(service: CloudService, access: CloudAccess, id: String, folder: String): Boolean {
            val file = files.first { it.id == id }
            if (files.any { it.folder == folder && it.name == file.name }) return false
            files = files.map { if (it.id == id) it.copy(folder = folder) else it }
            return true
        }

        override suspend fun copy(service: CloudService, access: CloudAccess, id: String, folder: String): Boolean {
            files = files + files.first { it.id == id }.copy(id = "$id copy", folder = folder)
            return true
        }
    }

    private class FakeCatalog : CatalogStore {
        var known = emptyList<KnownSource>()
        val applied = mutableListOf<CatalogChanges>()
        override suspend fun volumes() = emptyList<CatalogVolume>()
        override suspend fun knownSources(volumeId: String) = known
        override suspend fun apply(changes: CatalogChanges) { applied += changes }
        override suspend fun cloudCursor(volumeId: String) = applied.lastOrNull { volumeId in it.cloudCursors }?.cloudCursors?.get(volumeId)
    }

    private class FakeAccounts : CloudAccountStore {
        override fun accounts() = MutableStateFlow(listOf(CloudAccount("v1", CloudService.DROPBOX, "me", VolumeState.ONLINE)))
        override suspend fun connect(service: CloudService, accountKey: String, name: String, newVolumeId: String) = newVolumeId
        override suspend fun markInaccessible(volumeId: String) = Unit
    }

    private class FakeAuth : CloudAuthenticator {
        override val services = setOf(CloudService.DROPBOX)
        override fun authorizationUrl(service: CloudService, state: String, codeChallenge: String) = ""
        override suspend fun finish(service: CloudService, redirect: Map<String, String>, codeVerifier: String) = CloudGrant("", "", "")
        override suspend fun access(service: CloudService, token: String) = CloudAccess("access", token)
    }

    private class FakeTokens : CloudTokenStore {
        override fun put(ref: String, secret: String) = Unit
        override fun read(ref: String) = "token"
        override fun delete(ref: String) = Unit
    }

    private class DeviceReader : dev.irohaco.core.contracts.IndexImageReader {
        override suspend fun read(contentUri: String) = "device".toByteArray()
        override suspend fun readFrame(contentUri: String, timestampMs: Long) = "frame".toByteArray()
    }
}
