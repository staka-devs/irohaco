package dev.irohaco.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.irohaco.core.contracts.AnnotationAuthor
import dev.irohaco.core.contracts.AnnotationKind
import dev.irohaco.core.contracts.EmbeddingSpaceSpec
import dev.irohaco.core.contracts.IndexSource
import dev.irohaco.core.contracts.IndexItem
import dev.irohaco.core.contracts.IndexJobKind
import dev.irohaco.core.contracts.ModelArtifact
import dev.irohaco.core.contracts.VideoQuality
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** One space per signature, one target per image, and only images without a current vector are planned (M2-05). */
@RunWith(RobolectricTestRunner::class)
class RoomMediaIndexStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = IrohacoDatabaseFactory.open(context)
    private val store = RoomMediaIndexStore(db)
    private val sql get() = db.openHelper.writableDatabase
    private val spec = EmbeddingSpaceSpec("m", "d", 2, "L2", "q: ", null, "p")

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(IrohacoDatabaseFactory.NAME)
    }

    private suspend fun setUp() {
        RoomModelProfiles(db).register(ModelArtifact("m", "Model", "https://example.invalid/m", 1, "d"))
        sql.execSQL("INSERT INTO storage_volumes(volume_id, provider_volume_name, state) VALUES ('v', 'external_primary', 'ONLINE')")
        media("a", "IMAGE", "DCIM/Camera/", "AVAILABLE")
        media("b", "IMAGE", "Pictures/", "AVAILABLE")
        media("c", "VIDEO", "DCIM/Camera/", "AVAILABLE")
        media("d", "IMAGE", "DCIM/Camera/", "OFFLINE")
    }

    private fun media(id: String, kind: String, path: String, access: String) {
        sql.execSQL("INSERT INTO media_assets(asset_id, media_kind, first_seen_at) VALUES ('$id', '$kind', 0)")
        sql.execSQL(
            """INSERT INTO media_sources(source_id, asset_id, volume_id, media_store_id, content_uri, display_name, relative_path, mime_type,
                 file_size_bytes, observed_modified_at, access_state)
               VALUES ('s$id', '$id', 'v', ${id[0].code}, 'content://$id', '$id.jpg', '$path', 'image/jpeg', 10, 5, '$access')""",
        )
    }

    @Test
    fun `empty files and vector images are left out of plans and counts, and counted apart`() = runTest {
        setUp()
        media("e", "IMAGE", "DCIM/Camera/", "AVAILABLE")
        media("f", "IMAGE", "Download/", "AVAILABLE")
        sql.execSQL("UPDATE media_sources SET file_size_bytes = 0 WHERE asset_id = 'e'")
        sql.execSQL("UPDATE media_sources SET mime_type = 'image/svg+xml' WHERE asset_id = 'f'")
        val space = store.ensureSpace("s1", spec, "sig")
        assertEquals(setOf("asset:a", "asset:b"), store.plan(space, null, VideoQuality.BALANCED, 0).map { it.targetId }.toSet())
        assertEquals(2, store.pendingCount(space))
        assertEquals(2, store.unreadableCount())
        // A job planned before keeps the target; its file is skipped rather than failed again.
        assertNull(store.source("asset:e"))
    }

    @Test
    fun `a plan without cloud photos leaves out files that are only in the cloud`() = runTest {
        setUp()
        sql.execSQL("INSERT INTO storage_volumes(volume_id, provider_volume_name, state, volume_kind) VALUES ('cloud', 'GOOGLE_DRIVE:me', 'ONLINE', 'GOOGLE_DRIVE')")
        sql.execSQL("INSERT INTO media_assets(asset_id, media_kind, first_seen_at) VALUES ('g', 'IMAGE', 0)")
        sql.execSQL(
            """INSERT INTO media_sources(source_id, asset_id, volume_id, content_uri, display_name, relative_path, mime_type,
                 file_size_bytes, observed_modified_at, access_state, provider_item_id)
               VALUES ('sg', 'g', 'cloud', 'irohaco-cloud://cloud/x', 'g.jpg', 'Pictures/', 'image/jpeg', 10, 5, 'AVAILABLE', 'x')""",
        )
        val space = store.ensureSpace("s1", spec, "sig")
        assertEquals(setOf("asset:a", "asset:b"), store.plan(space, null, VideoQuality.BALANCED, 0, withCloud = false).map { it.targetId }.toSet())
        assertEquals(setOf("asset:a", "asset:b", "asset:g"), store.plan(space, null, VideoQuality.BALANCED, 0).map { it.targetId }.toSet())
    }

    @Test
    fun `the same signature gives the same space`() = runTest {
        setUp()
        val first = store.ensureSpace("s1", spec, "sig")
        assertEquals(first, store.ensureSpace("s2", spec, "sig"))
        assertEquals("s1", first)
    }

    @Test
    fun `plans available images in the chosen folders and skips ones already embedded`() = runTest {
        setUp()
        val space = store.ensureSpace("s1", spec, "sig")
        assertEquals(listOf(IndexItem("asset:a", "10:5")), store.plan(space, setOf("DCIM/Camera/"), VideoQuality.BALANCED, 0))
        assertEquals(setOf("asset:a", "asset:b"), store.plan(space, null, VideoQuality.BALANCED, 0).map { it.targetId }.toSet())
        assertEquals(false, store.hasVectors(space))

        val jobs = RoomIndexJobStore(db)
        jobs.create("j", space, IndexJobKind.INITIAL, true, 0, listOf(IndexItem("asset:a", "10:5")))
        jobs.commit("j", IndexItem("asset:a", "10:5"), "v", floatArrayOf(0.6f, 0.8f), 0)
        assertEquals(true, store.hasVectors(space))
        assertEquals(listOf("asset:b"), store.plan(space, null, VideoQuality.BALANCED, 0).map { it.targetId })

        // A new revision of the file is planned again.
        sql.execSQL("UPDATE media_sources SET observed_modified_at = 6 WHERE asset_id = 'a'")
        assertEquals(setOf(IndexItem("asset:a", "10:6"), IndexItem("asset:b", "10:5")), store.plan(space, null, VideoQuality.BALANCED, 0).toSet())
    }

    @Test
    fun `a folder is chosen on its place, and a bare path kept from before still names it on every place`() = runTest {
        setUp()
        sql.execSQL("INSERT INTO storage_volumes(volume_id, provider_volume_name, state) VALUES ('sd', '1234-abcd', 'ONLINE')")
        sql.execSQL("INSERT INTO media_assets(asset_id, media_kind, first_seen_at) VALUES ('e', 'IMAGE', 0)")
        sql.execSQL(
            """INSERT INTO media_sources(source_id, asset_id, volume_id, media_store_id, content_uri, display_name, relative_path, mime_type,
                 file_size_bytes, observed_modified_at, access_state)
               VALUES ('se', 'e', 'sd', 1001, 'content://e', 'e.jpg', 'DCIM/Camera/', 'image/jpeg', 10, 5, 'AVAILABLE')""",
        )
        val space = store.ensureSpace("s1", spec, "sig")

        assertEquals(listOf("asset:e"), store.plan(space, setOf("sd:DCIM/Camera/"), VideoQuality.BALANCED, 0).map { it.targetId })
        assertEquals(setOf("asset:a", "asset:e"), store.plan(space, setOf("DCIM/Camera/"), VideoQuality.BALANCED, 0).map { it.targetId }.toSet())
        // A whole place: the device with its SD cards, or a cloud account by its volume id.
        sql.execSQL("INSERT INTO storage_volumes(volume_id, provider_volume_name, state, volume_kind) VALUES ('cloud', 'PCLOUD:1', 'ONLINE', 'PCLOUD')")
        sql.execSQL("UPDATE media_sources SET volume_id = 'cloud', provider_item_id = 'x', media_store_id = NULL WHERE asset_id = 'b'")
        assertEquals(setOf("asset:a", "asset:e"), store.plan(space, setOf("device"), VideoQuality.BALANCED, 0).map { it.targetId }.toSet())
        assertEquals(listOf("asset:b"), store.plan(space, setOf("cloud"), VideoQuality.BALANCED, 0).map { it.targetId })
        assertEquals(2, store.pendingCount(space, setOf("device")))
        assertEquals(1, store.pendingCount(space, setOf("cloud")))
        assertEquals(1, store.pendingCount(space, setOf("cloud:Pictures/")))
        assertEquals(3, store.pendingCount(space))
    }

    @Test
    fun `a cloud video is not counted, as no index takes it`() = runTest {
        setUp()
        val space = store.ensureSpace("s1", spec, "sig")
        sql.execSQL("UPDATE media_sources SET observed_duration_ms = 25000 WHERE asset_id = 'c'")
        assertEquals(3, store.pendingCount(space))
        sql.execSQL("UPDATE media_sources SET provider_item_id = 'x', media_store_id = NULL WHERE asset_id = 'c'")
        assertEquals(2, store.pendingCount(space))
    }

    @Test
    fun `reads where an image is and its revision, and nothing once it is offline`() = runTest {
        setUp()
        store.plan(store.ensureSpace("s1", spec, "sig"), null, VideoQuality.BALANCED, 0)
        assertEquals(IndexSource.Image("content://a", "10:5"), store.source("asset:a"))
        sql.execSQL("UPDATE media_sources SET access_state = 'OFFLINE' WHERE asset_id = 'a'")
        assertNull(store.source("asset:a"))
    }

    @Test
    fun `a video gets one segment and frame per interval, read at the frame's time`() = runTest {
        setUp()
        sql.execSQL("UPDATE media_sources SET observed_duration_ms = 25000 WHERE asset_id = 'c'")
        val space = store.ensureSpace("s1", spec, "sig")
        val frames = store.plan(space, null, VideoQuality.BALANCED, 0).filter { it.targetId.startsWith("frame:") }
        assertEquals(3, frames.size)
        assertEquals(setOf("10:5"), frames.map { it.sourceRevisionDigest }.toSet())
        assertEquals(listOf(0L to 10_000L, 10_000L to 20_000L, 20_000L to 25_000L), segments())
        assertEquals(IndexSource.Frame("content://c", 22_500, "10:5"), store.source(frames.last().targetId))

        // Planning again adds nothing; a finer quality adds its own frames next to these.
        assertEquals(3, store.plan(space, null, VideoQuality.BALANCED, 0).count { it.targetId.startsWith("frame:") })
        assertEquals(9, store.plan(space, null, VideoQuality.THOROUGH, 0).count { it.targetId.startsWith("frame:") })
        assertEquals(3 + 9, segments().size)
        assertEquals(0, store.lowCoverageVideos().first())
    }

    @Test
    fun `a video longer than the frame limit is low coverage`() = runTest {
        setUp()
        sql.execSQL("UPDATE media_sources SET observed_duration_ms = ${4 * 3_600_000L} WHERE asset_id = 'c'")
        val frames = store.plan(store.ensureSpace("s1", spec, "sig"), null, VideoQuality.BALANCED, 0).count { it.targetId.startsWith("frame:") }
        assertEquals(VideoQuality.BALANCED.maxFrames, frames)
        assertEquals(1, store.lowCoverageVideos().first())
    }

    @Test
    fun `the pending count is what lacks a vector of its current revision, memos included`() = runTest {
        setUp()
        assertEquals(null, store.findSpace("sig"))
        // Before the first index: every available image (a, b); the video c has no known length.
        assertEquals(2, store.pendingCount(""))
        val space = store.ensureSpace("s1", spec, "sig")
        assertEquals(space, store.findSpace("sig"))
        store.plan(space, null, VideoQuality.BALANCED, 0)
        store.putVector(space, IndexItem("asset:a", "10:5"), "v1", floatArrayOf(0.6f, 0.8f), 0)
        assertEquals(1, store.pendingCount(space))
        sql.execSQL("UPDATE media_sources SET observed_modified_at = 6 WHERE asset_id = 'a'")
        assertEquals(2, store.pendingCount(space))
        RoomAnnotationStore(db).create("n", "b", AnnotationKind.CONTEXT, "メモ", AnnotationAuthor.USER, null, 0)
        assertEquals(3, store.pendingCount(space))
    }

    private fun segments() = sql.query("SELECT start_ms, end_ms FROM video_segments ORDER BY extraction_profile_id, start_ms").use {
        buildList { while (it.moveToNext()) add(it.getLong(0) to it.getLong(1)) }
    }
}
