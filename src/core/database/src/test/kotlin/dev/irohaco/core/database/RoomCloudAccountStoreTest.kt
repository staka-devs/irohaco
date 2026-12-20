package dev.irohaco.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.VolumeState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class RoomCloudAccountStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = IrohacoDatabaseFactory.open(context)
    private val store = RoomCloudAccountStore(db) { 7 }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(IrohacoDatabaseFactory.NAME)
    }

    @Test
    fun `connecting the same account again reuses its volume and brings it back online`() = runTest {
        assertEquals("v1", store.connect(CloudService.DROPBOX, "dbid:1", "old@example.com", "v1"))
        store.markInaccessible("v1")

        assertEquals("v1", store.connect(CloudService.DROPBOX, "dbid:1", "me@example.com", "v2"))

        assertEquals(listOf(CloudAccount("v1", CloudService.DROPBOX, "me@example.com", VolumeState.ONLINE)), store.accounts().first())
    }

    @Test
    fun `the device sync does not see cloud volumes, so it never takes them offline`() = runTest {
        sql("INSERT INTO storage_volumes(volume_id, provider_volume_name, state) VALUES ('d', 'external_primary', 'ONLINE')")
        store.connect(CloudService.ONEDRIVE, "drive-1", "me", "v1")

        assertEquals(listOf("d"), RoomCatalogStore(db).volumes().map { it.volumeId })
        assertEquals(listOf("v1"), store.accounts().first().map { it.volumeId })
    }

    @Test
    fun `disconnecting keeps the rows and marks the sources inaccessible with an access event`() = runTest {
        store.connect(CloudService.PCLOUD, "42", "me", "v1")
        sql("INSERT INTO media_assets(asset_id, media_kind, first_seen_at) VALUES ('a', 'IMAGE', 1)")
        sql(
            """INSERT INTO media_sources(source_id, asset_id, volume_id, provider_item_id, content_uri, display_name, mime_type,
                   file_size_bytes, access_state)
               VALUES ('s', 'a', 'v1', 'f1', 'irohaco-cloud://v1/f1', 'a.jpg', 'image/jpeg', 1, 'AVAILABLE')""",
        )

        store.markInaccessible("v1")

        assertEquals(VolumeState.INACCESSIBLE, store.accounts().first().single().state)
        assertEquals(1, count("SELECT count(*) FROM media_sources WHERE source_id = 's' AND access_state = 'INACCESSIBLE'"))
        assertEquals(1, count("SELECT count(*) FROM media_access_events WHERE source_id = 's' AND access_event_code = 'REVOKED'"))
    }

    private fun sql(statement: String) = db.openHelper.writableDatabase.execSQL(statement)

    private fun count(sql: String): Int = db.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }
}
