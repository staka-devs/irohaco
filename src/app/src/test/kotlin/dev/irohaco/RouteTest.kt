package dev.irohaco

import dev.irohaco.core.application.MakeImages
import dev.irohaco.core.application.ReadQuery
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.domain.GeoBounds
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.feature.timeline.library.MediaList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTest {
    @Test
    fun `viewer routes keep the asset id and the optional start position`() {
        assertEquals(Route.Viewer("a-1", null, null), Route.parseViewer(Route.viewer("a-1")))
        assertEquals(Route.Viewer("a-1", 42_000L, null), Route.parseViewer(Route.playVideoAt("a-1", 42_000)))
    }

    @Test
    fun `a viewer over a folder keeps the volume and the path, even odd ones`() {
        val folder = MediaList.Folder(FolderRef("v@1", "Pictures/a@b|c/"))
        assertEquals(Route.Viewer("a-1", null, folder), Route.parseViewer(Route.viewer("a-1", folder)))
        val root = MediaList.Folder(FolderRef("v", ""))
        assertEquals(Route.Viewer("a-1", null, root), Route.parseViewer(Route.viewer("a-1", root)))
        assertFalse(Route.isList(Route.viewer("a-1", root)))
    }

    @Test
    fun `album, tag and favorites routes round-trip`() {
        listOf(MediaList.Album("al-1"), MediaList.Tag("t-1"), MediaList.Favorites, MediaList.Place("三好市, 徳島県", inferred = true), MediaList.Place("徳島県"), MediaList.Place("徳島県", dates = 1L to 2L), MediaList.Area(GeoBounds(34.0, 134.5, 34.1, 134.6), dates = 1L to 2L), MediaList.Area(GeoBounds(34.0, 134.5, 34.1, 134.6), inferred = true), MediaList.Area(GeoBounds(-1.5, -2.0, 1.5, 2.0))).forEach { list ->
            assertTrue(Route.isList(Route.list(list)))
            assertEquals(list, Route.parseList(Route.list(list)))
            assertEquals(Route.Viewer("a-1", null, list), Route.parseViewer(Route.viewer("a-1", list)))
        }
    }

    @Test
    fun `a chat's photos route keeps the words and conditions whole`() {
        val read = ReadQuery("花火: viewer:a-1", 1L, 2L, MediaKind.IMAGE, place = "大阪府")
        assertTrue(Route.isPhotosFor(Route.photosFor(read)))
        assertFalse(Route.isSimilar(Route.photosFor(read)))
        assertEquals(read, Route.parsePhotosFor(Route.photosFor(read)))
        assertEquals(ReadQuery("去年の動画"), Route.parsePhotosFor(Route.photosFor(ReadQuery("去年の動画"))))
    }

    @Test
    fun `the location history route carries the picked photos, or none`() {
        assertTrue(Route.isLocationHistory(Route.locationHistory(emptyList())))
        assertEquals(null, Route.parseLocationHistory(Route.locationHistory(emptyList())))
        assertEquals(setOf("a-1", "b-2"), Route.parseLocationHistory(Route.locationHistory(listOf("a-1", "b-2"))))
    }

    @Test
    fun `the photo to change keeps its file and its address whole`() {
        val source = MakeImages.Source.Photo("a-1", "content://media/external/images/media/42")
        assertTrue(Route.isEditImage(Route.editImage(source)))
        assertFalse(Route.isSimilar(Route.editImage(source)))
        assertEquals(source, Route.parseEditImage(Route.editImage(source)))
    }

    @Test
    fun `the map and the photos with no place keep their days, or none`() {
        assertTrue(Route.isUnplaced(Route.unplaced(null)))
        assertEquals(null, Route.parseDates(Route.unplaced(null)))
        assertEquals(10L to 20L, Route.parseDates(Route.unplaced(10L to 20L)))
        assertTrue(Route.isMap(Route.map(10L to 20L)))
        assertEquals(10L to 20L, Route.parseDates(Route.map(10L to 20L)))
        assertFalse(Route.isLocationHistory(Route.unplaced(null)))
    }
}
