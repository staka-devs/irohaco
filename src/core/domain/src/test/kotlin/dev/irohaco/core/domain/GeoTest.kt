package dev.irohaco.core.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeoTest {
    private val tokyo = GeoPoint(35.6812, 139.7671)
    private val tokyoNear = GeoPoint(35.6815, 139.7675)
    private val osaka = GeoPoint(34.7025, 135.4959)

    @Test
    fun `nearby points become one counted group, far ones stay apart`() {
        val clusters = clusterPoints(listOf(tokyo, tokyoNear, osaka), zoom = 10.0)
        assertEquals(listOf(1, 2), clusters.map { it.count }.sorted())
        val pair = clusters.single { it.count == 2 }
        assertTrue(tokyo in pair.bounds && tokyoNear in pair.bounds)
        assertEquals(GeoBounds(35.6812, 139.7671, 35.6815, 139.7675), pair.bounds)
    }

    @Test
    fun `zooming out merges what zooming in keeps apart`() {
        assertEquals(1, clusterPoints(listOf(tokyo, osaka), zoom = 2.0).size)
        assertEquals(2, clusterPoints(listOf(tokyo, osaka), zoom = 8.0).size)
        assertEquals(2, clusterPoints(listOf(tokyo, tokyoNear), zoom = 20.0).size)
        // Each marker shows the photo of its group's first point (the newest, as the store lists them).
        assertEquals(listOf(0, 1), clusterPoints(listOf(osaka, tokyo, tokyoNear), zoom = 10.0).map { it.first }.sorted())
    }

    @Test
    fun `by place, zooming in goes from distance to prefecture to city and back to distance`() {
        val naruto = GeoPoint(34.17, 134.61)
        val tokushima = GeoPoint(34.07, 134.55)
        val points = listOf(tokushima, naruto, osaka, tokyo)
        val places = listOf("徳島市, 徳島県", "鳴門市, 徳島県", "大阪市, 大阪府", null)
        fun at(zoom: Double) = clusterByPlace(points, places, zoom)

        assertEquals(clusterPoints(points, 3.0), at(3.0))
        assertEquals(mapOf("徳島県" to 2, "大阪府" to 1, null to 1), at(6.0).associate { it.place to it.count })
        assertEquals(setOf("徳島市, 徳島県", "鳴門市, 徳島県", "大阪市, 大阪府", null), at(10.0).map { it.place }.toSet())
        assertEquals(3, at(10.0).single { it.place == null }.first) // still the index in the whole list
        assertEquals(clusterPoints(points, 14.0), at(14.0))
    }

    @Test
    fun `a city whose middle is out of view is shown at its points in view, with its whole count`() {
        val west = GeoPoint(34.0, 134.0)
        val east = GeoPoint(34.0, 135.0)
        val group = clusterByPlace(listOf(west, east), listOf("A, B", "A, B"), 10.0, GeoBounds(33.9, 134.9, 34.1, 135.1)).single()
        assertEquals(east, group.center)
        assertEquals(2, group.count)
    }

    @Test
    fun `bounds include their edges`() {
        val bounds = GeoBounds(0.0, 0.0, 1.0, 1.0)
        assertTrue(GeoPoint(1.0, 0.0) in bounds)
        assertEquals(false, GeoPoint(1.1, 0.0) in bounds)
    }
}
