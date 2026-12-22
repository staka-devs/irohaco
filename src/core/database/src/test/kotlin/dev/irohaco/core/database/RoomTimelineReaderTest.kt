package dev.irohaco.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.irohaco.core.contracts.CatalogChanges
import dev.irohaco.core.contracts.CatalogVolume
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.MediaStoreEntry
import dev.irohaco.core.contracts.NewCatalogAsset
import dev.irohaco.core.contracts.TimelineLabel
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.TimelineSortKey
import dev.irohaco.core.domain.AssetAvailability
import dev.irohaco.core.domain.GeoBounds
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class RoomTimelineReaderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = IrohacoDatabaseFactory.open(context)
    private val reader = RoomTimelineReader(db)

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(IrohacoDatabaseFactory.NAME)
    }

    @Test
    fun `pages available media newest first and falls back to the modification time`() = runTest {
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(
                    asset("a", id = 1, taken = 300, modified = 9_000),
                    asset("b", id = 2, taken = null, modified = 200),
                    asset("c", id = 3, taken = 300, modified = 1),
                    asset("d", id = 4, taken = 100, modified = 1),
                    asset("hidden", id = 5, taken = 999, modified = 1),
                ),
                availability = mapOf("s-hidden" to AssetAvailability.INACCESSIBLE),
            ),
        )

        assertEquals(4, reader.count(newest))
        val first = reader.page(newest, offset = 0, limit = 2)
        assertEquals(listOf("c", "a"), first.map { it.assetId }) // same time: asset id breaks the tie
        assertEquals("image/jpeg", first.first().mimeType) // the grid marks GIFs by it (GAL-016)
        val rest = reader.page(newest, offset = 2, limit = 10)
        assertEquals(listOf("b" to 200L, "d" to 100L), rest.map { it.assetId to it.sortTimeMs })
        assertEquals(listOf(0, 1, 2, 3), listOf("c", "a", "b", "d").map { reader.indexOf(newest, it) })
        // Once the labels are read, pages come from that order by id, the same as sorted.
        reader.labels(newest)
        assertEquals(first + rest, reader.page(newest, offset = 0, limit = 2) + reader.page(newest, offset = 2, limit = 10))
        assertEquals(null, reader.indexOf(newest, "hidden"))
        // A date group: from inclusive, until exclusive, hidden files left out, in the timeline's order.
        assertEquals(listOf("c", "a", "b"), reader.between(newest, 200, 301).map { it.assetId })
        assertEquals(listOf("d"), reader.between(newest, 0, 200).map { it.assetId })
    }

    @Test
    fun `on this day lists the same day of earlier years, not today or other days`() = runTest {
        val today = java.time.LocalDate.now()
        fun noon(day: java.time.LocalDate) = day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(
                    asset("lastYear", id = 1, taken = noon(today.minusYears(1)), modified = 1),
                    asset("twoYears", id = 2, taken = noon(today.minusYears(2)), modified = 1),
                    asset("otherDay", id = 3, taken = noon(today.minusYears(1).minusDays(3)), modified = 1),
                    asset("today", id = 4, taken = noon(today), modified = 1),
                ),
            ),
        )
        val query = TimelineQuery(onThisDay = java.time.MonthDay.from(today))
        assertEquals(listOf("lastYear", "twoYears"), reader.page(query, 0, 10).map { it.assetId })
    }

    @Test
    fun `sorts by name or size in either direction and filters by kind`() = runTest {
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(
                    asset("a", id = 1, taken = 1, modified = 1, fileName = "beach.jpg", size = 300),
                    asset("b", id = 2, taken = 2, modified = 1, fileName = "Apple.jpg", size = 100),
                    asset("c", id = 3, taken = 3, modified = 1, fileName = "clip.mp4", size = 300, kind = MediaKind.VIDEO),
                ),
            ),
        )
        suspend fun order(query: TimelineQuery) = reader.page(query, 0, 10).map { it.assetId }

        assertEquals(listOf("b", "a", "c"), order(TimelineQuery(TimelineSortKey.NAME, descending = false))) // case-insensitive
        assertEquals(listOf("c", "a", "b"), order(TimelineQuery(TimelineSortKey.NAME, descending = true)))
        assertEquals(listOf("c", "a", "b"), order(TimelineQuery(TimelineSortKey.SIZE, descending = true))) // equal size: id breaks the tie
        assertEquals(listOf("b", "a", "c"), order(TimelineQuery(TimelineSortKey.SIZE, descending = false)))
        assertEquals(listOf("a", "b", "c"), order(TimelineQuery(TimelineSortKey.TAKEN, descending = false)))

        val videos = TimelineQuery(kind = MediaKind.VIDEO)
        assertEquals(1, reader.count(videos))
        assertEquals(listOf("c"), order(videos))
        assertEquals(null, reader.indexOf(videos, "a"))
        val photosByName = TimelineQuery(TimelineSortKey.NAME, descending = false, kind = MediaKind.IMAGE)
        assertEquals(listOf(0, 1), listOf("b", "a").map { reader.indexOf(photosByName, it) })

        // The dates taken: from inclusive, until exclusive, with the other filters.
        val days = TimelineQuery(TimelineSortKey.TAKEN, descending = false, takenFromMs = 2, takenUntilMs = 3)
        assertEquals(listOf("b"), order(days))
        assertEquals(1, reader.count(days))
        assertEquals(listOf("b", "c"), order(days.copy(takenUntilMs = null)))
        assertEquals(listOf("b"), order(days.copy(takenUntilMs = null, kind = MediaKind.IMAGE)))
        assertEquals(TimelineQuery(TimelineSortKey.TAKEN, descending = false), days.unfiltered())
    }

    @Test
    fun `sorts by the distance from a place, guessed places only when asked, files without one last`() = runTest {
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(asset("far", 1, 1, 1), asset("near", 2, 2, 1), asset("guessed", 3, 3, 1), asset("none", 4, 4, 1)),
            ),
        )
        fun place(id: String, asset: String, lat: Double, lon: Double, source: String, status: String) = db.openHelper.writableDatabase.execSQL(
            "INSERT INTO location_evidence(evidence_id, asset_id, evidence_source, evidence_status, latitude, longitude) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(id, asset, source, status, lat, lon),
        )
        place("l1", "far", 43.06, 141.35, "EXIF", "CONFIRMED") // Sapporo
        place("l2", "near", 35.69, 139.70, "EXIF", "CONFIRMED") // Tokyo
        place("l3", "guessed", 35.68, 139.76, "NEARBY_MEDIA", "CANDIDATE")
        val fromTokyo = TimelineQuery(TimelineSortKey.DISTANCE, descending = false, near = GeoPoint(35.68, 139.76))
        suspend fun order(query: TimelineQuery) = reader.page(query, 0, 10).map { it.assetId }

        assertEquals(listOf("near", "far", "guessed", "none"), order(fromTokyo))
        assertEquals(listOf("guessed", "near", "far", "none"), order(fromTokyo.copy(nearIncludesInferred = true)))
        assertEquals(listOf("far", "near", "none", "guessed"), order(fromTokyo.copy(descending = true))) // no place: last, id breaks the tie
        // Once the labels are read, a page comes from that order, with the same files and distances.
        val slow = reader.page(fromTokyo, 0, 10)
        reader.labels(fromTokyo)
        assertEquals(slow, reader.page(fromTokyo, 0, 10))
        assertEquals(listOf(true, true, false, false), slow.map { it.distanceKm != null })

        // A place name or one of its parts narrows to the files there; a guessed place does not count.
        db.openHelper.writableDatabase.execSQL("UPDATE location_evidence SET place_text = '札幌市, 北海道' WHERE evidence_id = 'l1'")
        db.openHelper.writableDatabase.execSQL("UPDATE location_evidence SET place_text = '新宿区, 東京都' WHERE evidence_id = 'l2'")
        db.openHelper.writableDatabase.execSQL("UPDATE location_evidence SET place_text = '千代田区, 東京都' WHERE evidence_id = 'l3'")
        assertEquals(listOf("near"), order(TimelineQuery(place = "東京都")))
        assertEquals(listOf("far"), order(TimelineQuery(place = "札幌市")))
        assertEquals(listOf("far"), order(TimelineQuery(place = "札幌市, 北海道")))
        assertEquals(emptyList(), order(TimelineQuery(place = "京都")))

        // Asked to, the place filters count a guessed place too.
        assertEquals(listOf("guessed", "near"), order(TimelineQuery(place = "東京都", placesIncludeInferred = true)))
        assertEquals(listOf("guessed", "near", "far"), order(TimelineQuery(located = true, placesIncludeInferred = true)))
        assertEquals(listOf("none"), order(TimelineQuery(located = false, placesIncludeInferred = true)))
        assertEquals(listOf("guessed"), order(TimelineQuery(area = GeoBounds(35.675, 139.75, 35.685, 139.77), placesIncludeInferred = true)))
        assertEquals(emptyList(), order(TimelineQuery(area = GeoBounds(35.675, 139.75, 35.685, 139.77))))
    }

    @Test
    fun `labels a position by the field it is sorted on, for the fast scrollbar`() = runTest {
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(asset("a", id = 1, taken = 1_000, modified = 1, fileName = "beach.jpg", size = 300)),
            ),
        )
        assertEquals(listOf(TimelineLabel.Taken(1_000)), reader.labels(TimelineQuery(TimelineSortKey.TAKEN)))
        assertEquals(listOf(TimelineLabel.Name('B')), reader.labels(TimelineQuery(TimelineSortKey.NAME)))
        assertEquals(listOf(TimelineLabel.Size(300)), reader.labels(TimelineQuery(TimelineSortKey.SIZE)))
        assertEquals(listOf(TimelineLabel.Rating(0)), reader.labels(TimelineQuery(TimelineSortKey.RATING)))
    }

    @Test
    fun `a file is in hidden folders only when every available copy is`() = runTest {
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(
                    asset("hidden", id = 1, taken = 1, modified = 1, path = "Private/"),
                    asset("shown", id = 2, taken = 1, modified = 1, path = "DCIM/"),
                    asset("copied", id = 3, taken = 1, modified = 1, path = "Private/"),
                    asset("root", id = 4, taken = 1, modified = 1),
                ),
            ),
        )
        db.openHelper.writableDatabase.execSQL(
            """INSERT INTO media_sources(source_id, asset_id, volume_id, media_store_id, content_uri, display_name, relative_path, mime_type, file_size_bytes, access_state)
               VALUES ('s-copy', 'copied', 'v1', 5, 'content://media/5', '5.jpg', 'DCIM/', 'image/jpeg', 1, 'AVAILABLE')""",
        )
        assertEquals(setOf("hidden"), reader.onlyIn(setOf(FolderRef("v1", "Private/"))))
        assertEquals(setOf("hidden", "root"), reader.onlyIn(setOf(FolderRef("v1", "Private/"), FolderRef("v1", ""))))
        assertEquals(setOf("hidden", "shown", "copied"), reader.onlyIn(setOf(FolderRef("v1", "Private/"), FolderRef("v1", "DCIM/"))))
        assertEquals(emptySet(), reader.onlyIn(emptySet()))
    }

    @Test
    fun `unchecked places leave the timeline, and search leaves out a file only when every copy is in one`() = runTest {
        RoomCatalogStore(db).apply(
            CatalogChanges(
                observedAtMs = 1,
                newVolumes = listOf(CatalogVolume("v1", "external_primary", null, null)),
                newAssets = listOf(asset("phone", id = 1, taken = 2, modified = 1), asset("both", id = 2, taken = 1, modified = 1)),
            ),
        )
        RoomCloudAccountStore(db).connect(CloudService.DROPBOX, "dbid", "me", "c1")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("INSERT INTO media_assets(asset_id, media_kind, first_seen_at) VALUES ('cloud', 'IMAGE', 3)")
        listOf("cloud" to "f1", "both" to "f2").forEach { (asset, item) ->
            sql.execSQL(
                """INSERT INTO media_sources(source_id, asset_id, volume_id, provider_item_id, content_uri, display_name, mime_type, file_size_bytes, access_state)
                   VALUES ('c-$item', '$asset', 'c1', '$item', 'irohaco-cloud://c1/$item', '$item.jpg', 'image/jpeg', 1, 'AVAILABLE')""",
            )
        }
        suspend fun shown(vararg hidden: String) = reader.page(TimelineQuery(hiddenSources = hidden.toSet()), 0, 10).map { it.assetId }.toSet()

        assertEquals(setOf("phone", "both", "cloud"), shown())
        assertEquals(setOf("both", "cloud"), shown(TimelineQuery.DEVICE))
        assertEquals(setOf("phone", "both"), shown("c1"))
        assertEquals(setOf("cloud"), reader.onlyFromHidden(setOf("c1")))
        assertEquals(setOf("phone"), reader.onlyFromHidden(setOf(TimelineQuery.DEVICE)))
        assertEquals(emptySet(), reader.onlyFromHidden(emptySet()))
    }

    private val newest = TimelineQuery()

    private fun asset(
        name: String,
        id: Long,
        taken: Long?,
        modified: Long,
        fileName: String = "$id.jpg",
        size: Long = 1,
        kind: MediaKind = MediaKind.IMAGE,
        path: String? = null,
    ) = NewCatalogAsset(
        discoveryId = "d-$name",
        assetId = name,
        sourceId = "s-$name",
        volumeId = "v1",
        entry = MediaStoreEntry(id, kind, "content://media/$id", fileName, path, "image/jpeg", size, modified, taken),
    )
}
