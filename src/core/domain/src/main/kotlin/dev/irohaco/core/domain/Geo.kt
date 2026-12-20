package dev.irohaco.core.domain

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/** A rectangle on the map, edges included (PRD GAL-017). Never crosses the antimeridian here. */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    operator fun contains(point: GeoPoint): Boolean =
        point.latitude in south..north && point.longitude in west..east
}

/**
 * Nearby points shown as one marker with a count; tapping it opens the photos in [bounds].
 * [first] is the index in the input of the group's first point, whose photo the marker shows (M1-29).
 * [place] is the place name all of the group shares, when it was grouped by place.
 */
data class GeoCluster(val center: GeoPoint, val count: Int, val bounds: GeoBounds, val first: Int = 0, val place: String? = null)

/**
 * Groups points that fall in the same square of the map at [zoom] (Web Mercator, as both map
 * libraries draw). [cellsPerTile] squares across one 256-pixel tile make a square about
 * 256 / [cellsPerTile] pixels wide on screen. The map library is not asked to cluster, so both
 * maps show the same groups (ADR-0011).
 */
fun clusterPoints(points: List<GeoPoint>, zoom: Double, cellsPerTile: Int = 4): List<GeoCluster> =
    clusterByCell(points.withIndex().toList(), zoom, cellsPerTile)

/** From here in, a prefecture's photos are one group; further out the prefectures themselves would overlap. */
private const val PREFECTURE_FROM_ZOOM = 5.0

/** From here in, a city's photos are one group. */
private const val CITY_FROM_ZOOM = 8.0

/** From here in, a whole city no longer fits the screen, so its photos are grouped by distance again. */
private const val STREET_FROM_ZOOM = 12.0

/**
 * Groups points by prefecture and, zoomed in, by city, from [places]: each point's name as "city, prefecture".
 * Points without a name, and every point further out or closer in than that, group by distance. A group whose
 * middle is outside [view] is centered on its points inside, so a city never goes missing from its own streets.
 */
fun clusterByPlace(points: List<GeoPoint>, places: List<String?>, zoom: Double, view: GeoBounds? = null): List<GeoCluster> {
    if (zoom < PREFECTURE_FROM_ZOOM || zoom >= STREET_FROM_ZOOM) return clusterPoints(points, zoom)
    val (named, unnamed) = points.withIndex().partition { !places[it.index].isNullOrEmpty() }
    val groups = named.groupBy { (i, _) -> places[i]!!.let { if (zoom < CITY_FROM_ZOOM) it.substringAfterLast(", ") else it } }
    return groups.map { (place, group) ->
        val cluster = clusterOf(group).copy(place = place)
        val inView = if (view == null || cluster.center in view) emptyList() else group.filter { it.value in view }
        if (inView.isEmpty()) cluster else cluster.copy(center = clusterOf(inView).center)
    } + clusterByCell(unnamed, zoom, cellsPerTile = 4)
}

private fun clusterByCell(points: List<IndexedValue<GeoPoint>>, zoom: Double, cellsPerTile: Int): List<GeoCluster> {
    val scale = 2.0.pow(zoom) * cellsPerTile
    return points.groupBy { (_, p) ->
        val x = floor((p.longitude + 180.0) / 360.0 * scale).toLong()
        val latRad = p.latitude.coerceIn(-85.0511, 85.0511) * PI / 180.0
        val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * scale).toLong()
        x to y
    }.values.map(::clusterOf)
}

private fun clusterOf(indexed: List<IndexedValue<GeoPoint>>): GeoCluster {
    val group = indexed.map { it.value }
    return GeoCluster(
        center = GeoPoint(group.sumOf { it.latitude } / group.size, group.sumOf { it.longitude } / group.size),
        count = group.size,
        bounds = GeoBounds(
            south = group.minOf { it.latitude },
            west = group.minOf { it.longitude },
            north = group.maxOf { it.latitude },
            east = group.maxOf { it.longitude },
        ),
        first = indexed.first().index,
    )
}
