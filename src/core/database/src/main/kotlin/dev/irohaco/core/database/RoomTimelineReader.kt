package dev.irohaco.core.database

import dev.irohaco.core.domain.GeoPoint
import androidx.sqlite.db.SimpleSQLiteQuery
import dev.irohaco.core.contracts.FolderMedia
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.MediaItems
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.contracts.TimelineLabel
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.TimelineReader
import dev.irohaco.core.contracts.TimelineSortKey
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.withContext

class RoomTimelineReader(private val db: IrohacoDatabase) : TimelineReader, MediaItems, FolderMedia {
    override suspend fun onlyIn(folders: Set<FolderRef>): Set<String> {
        if (folders.isEmpty()) return emptySet()
        val inFolders = { alias: String -> folders.joinToString(" OR ") { "($alias.volume_id = ? AND ${PATH.replace("s.", "$alias.")} = ?)" } }
        val args = folders.flatMap { listOf(it.volumeId, it.relativePath) }
        return withContext(Dispatchers.IO) {
            db.openHelper.readableDatabase.query(
                """SELECT DISTINCT s.asset_id FROM media_sources s WHERE s.access_state = 'AVAILABLE' AND (${inFolders("s")})
                     AND NOT EXISTS (SELECT 1 FROM media_sources o WHERE o.asset_id = s.asset_id AND +o.access_state = 'AVAILABLE' AND NOT (${inFolders("o")}))""",
                (args + args).toTypedArray(),
            ).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        }
    }

    /** Files none of whose places the user left checked in the Photos tab's side sheet, which search leaves out too (ADR-0035). */
    suspend fun onlyFromHidden(sources: Set<String>): Set<String> {
        if (sources.isEmpty()) return emptySet()
        return withContext(Dispatchers.IO) {
            // "+" keeps SQLite on the asset index: by the access_state index it read every source again for each file.
            db.openHelper.readableDatabase.query(
                """SELECT DISTINCT a.asset_id FROM media_assets a JOIN media_sources s0 ON s0.asset_id = a.asset_id AND s0.access_state = 'AVAILABLE'
                     WHERE NOT EXISTS (SELECT 1 FROM media_sources s WHERE s.asset_id = a.asset_id AND +s.access_state = 'AVAILABLE'${shown(sources)})""",
                shownArgs(sources),
            ).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        }
    }

    // A file in two places has two sources; the result keeps one row per asset.
    override suspend fun items(assetIds: List<String>, tagIds: Set<String>, favoritesOnly: Boolean): List<TimelineItem> = assetIds.distinct().chunked(MAX_ARGS).flatMap { ids ->
        db.timelineDao().page(
            SimpleSQLiteQuery(
                """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, s.content_uri AS contentUri, $TIME AS sortTimeMs, s.mime_type AS mimeType,
                          s.observed_duration_ms AS durationMs, s.display_name AS displayName, s.file_size_bytes AS sizeBytes, COALESCE(r.rating, 0) AS rating, $HAS_LOCATION AS hasLocation, NULL AS distance
                   $FROM WHERE s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL AND a.asset_id IN (${ids.joinToString { "?" }})
                     ${HAS_TAG.repeat(tagIds.size)}${if (favoritesOnly) " AND r.is_favorite = 1" else ""}""",
                (ids + tagIds).toTypedArray(),
            ),
        ).map { TimelineItem(it.assetId, MediaKind.valueOf(it.mediaKind), it.contentUri, it.sortTimeMs, it.mimeType, it.durationMs, it.displayName, it.sizeBytes, it.rating ?: 0, it.hasLocation == true) }
    }.distinctBy { it.assetId }

    override suspend fun count(query: TimelineQuery): Int =
        db.timelineDao().count(SimpleSQLiteQuery("SELECT count(*) $FROM${album(query)} ${where(query)}", arrayOf(*fromArgs(query), *args(query))))

    // The order of the last query whose labels were read. Sorting the whole library takes most of a page's time, and
    // the grid reads the labels first, so its pages read that order's ids instead of sorting again at every jump.
    @Volatile private var order: Pair<TimelineQuery, List<String>>? = null

    override suspend fun page(query: TimelineQuery, offset: Int, limit: Int): List<TimelineItem> {
        val ids = order?.takeIf { it.first == query }?.second
        if (ids != null && offset in 0..ids.size) {
            val slice = ids.subList(offset, minOf(ids.size, offset + limit))
            // A file gone since the order was read leaves a gap; the slow path then reads the order as it is now.
            byIds(query, slice).takeIf { it.size == slice.size }?.let { return it }
        }
        return sorted(query, offset, limit)
    }

    private suspend fun byIds(query: TimelineQuery, ids: List<String>): List<TimelineItem> {
        val rows = ids.chunked(MAX_ARGS).flatMap { chunk ->
            db.timelineDao().page(
                SimpleSQLiteQuery(
                    """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, s.content_uri AS contentUri, $TIME AS sortTimeMs, s.mime_type AS mimeType,
                              s.observed_duration_ms AS durationMs, s.display_name AS displayName, s.file_size_bytes AS sizeBytes,
                              COALESCE(r.rating, 0) AS rating, $HAS_LOCATION AS hasLocation, ${distanceColumn(query)} AS distance
                       $FROM ${nearest(query, only = chunk.size)} WHERE s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL AND a.asset_id IN (${chunk.joinToString { "?" }})""",
                    (if (measured(query) != null) chunk + chunk else chunk).toTypedArray(),
                ),
            )
        }.associateBy { it.assetId }
        return ids.mapNotNull { rows[it] }.map { TimelineItem(it.assetId, MediaKind.valueOf(it.mediaKind), it.contentUri, it.sortTimeMs, it.mimeType, it.durationMs, it.displayName, it.sizeBytes, it.rating ?: 0, it.hasLocation == true, it.distance?.let(::km)) }
    }

    private suspend fun sorted(query: TimelineQuery, offset: Int, limit: Int): List<TimelineItem> =
        db.timelineDao().page(
            SimpleSQLiteQuery(
                """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, s.content_uri AS contentUri, $TIME AS sortTimeMs, s.mime_type AS mimeType,
                          s.observed_duration_ms AS durationMs, s.display_name AS displayName, s.file_size_bytes AS sizeBytes,
                          COALESCE(r.rating, 0) AS rating, $HAS_LOCATION AS hasLocation, ${distanceColumn(query)} AS distance
                   ${from(query)} ${where(query)} ORDER BY ${orderBy(query)} LIMIT ? OFFSET ?""",
                arrayOf(*fromArgs(query), *args(query), limit, offset),
            ),
        ).map { TimelineItem(it.assetId, MediaKind.valueOf(it.mediaKind), it.contentUri, it.sortTimeMs, it.mimeType, it.durationMs, it.displayName, it.sizeBytes, it.rating ?: 0, it.hasLocation == true, it.distance?.let(::km)) }

    override suspend fun indexOf(query: TimelineQuery, assetId: String): Int? =
        db.timelineDao().indexOf(
            SimpleSQLiteQuery(
                """SELECT rn FROM (SELECT a.asset_id AS id, ROW_NUMBER() OVER (ORDER BY ${orderBy(query)}) - 1 AS rn
                   ${from(query)} ${where(query)}) WHERE id = ?""",
                arrayOf(*fromArgs(query), *args(query), assetId),
            ),
        )

    override suspend fun between(query: TimelineQuery, fromMs: Long, untilMs: Long): List<TimelineItem> =
        db.timelineDao().page(
            SimpleSQLiteQuery(
                """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, s.content_uri AS contentUri, $TIME AS sortTimeMs, s.mime_type AS mimeType,
                          s.observed_duration_ms AS durationMs, s.display_name AS displayName, s.file_size_bytes AS sizeBytes,
                          COALESCE(r.rating, 0) AS rating, $HAS_LOCATION AS hasLocation, ${distanceColumn(query)} AS distance
                   ${from(query)} ${where(query)} AND $TIME >= ? AND $TIME < ? ORDER BY ${orderBy(query)}""",
                arrayOf(*fromArgs(query), *args(query), fromMs, untilMs),
            ),
        ).map { TimelineItem(it.assetId, MediaKind.valueOf(it.mediaKind), it.contentUri, it.sortTimeMs, it.mimeType, it.durationMs, it.displayName, it.sizeBytes, it.rating ?: 0, it.hasLocation == true, it.distance?.let(::km)) }

    override suspend fun labels(query: TimelineQuery): List<TimelineLabel> =
        db.timelineDao().labelRows(
            SimpleSQLiteQuery(
                """SELECT a.asset_id AS assetId, $TIME AS takenMs, s.display_name AS displayName, s.file_size_bytes AS sizeBytes, COALESCE(r.rating, 0) AS rating, ${distanceColumn(query)} AS distance
                   ${from(query)} ${where(query)} ORDER BY ${orderBy(query)}""",
                arrayOf(*fromArgs(query), *args(query)),
            ),
        ).also { rows -> order = query to rows.map { it.assetId } }.map { row -> label(query, row) }

    private fun label(query: TimelineQuery, row: LabelRow): TimelineLabel =
        when (query.sortKey) {
            TimelineSortKey.TAKEN -> TimelineLabel.Taken(row.takenMs)
            TimelineSortKey.NAME -> TimelineLabel.Name(row.displayName.firstOrNull()?.uppercaseChar() ?: '#')
            TimelineSortKey.SIZE -> TimelineLabel.Size(row.sizeBytes)
            TimelineSortKey.RATING -> TimelineLabel.Rating(row.rating)
            TimelineSortKey.DISTANCE -> TimelineLabel.Distance(row.distance?.let(::km))
        }

    /**
     * Emits once on subscription as well: a sync that finishes after the first page loads but before
     * this flow is collected would otherwise leave the timeline showing stale rows.
     */
    override fun changes(): Flow<Unit> =
        db.invalidationTracker.createFlow("media_sources", "media_assets", "media_ratings", "media_tags", "album_items", "metadata_override_values", "location_evidence", emitInitialState = true).withIndex().map { (i, _) -> if (i > 0) order = null }

    private companion object {
        // shortcut: no index on the sort expressions yet; add them if M0-13 measures slow pages at 10k items.
        const val FROM = "FROM media_sources s JOIN media_assets a ON a.asset_id = s.asset_id " +
            "LEFT JOIN media_ratings r ON r.asset_id = a.asset_id"
        const val MAX_ARGS = 500

        /** One per tag the items must all carry. */
        const val HAS_TAG = " AND EXISTS (SELECT 1 FROM media_tags mt WHERE mt.asset_id = a.asset_id AND mt.tag_id = ?)"

        /** The pin in the grid: only the place the app shows, never a guess. */
        const val HAS_LOCATION = "EXISTS (SELECT 1 FROM location_evidence le WHERE le.asset_id = a.asset_id AND $SHOWN)"

        /** Has one of [places], a condition on `le`. */
        fun hasLocation(places: String) = "EXISTS (SELECT 1 FROM location_evidence le WHERE le.asset_id = a.asset_id AND $places)"

        const val TIME = "COALESCE($EDITED_TAKEN, s.observed_taken_at, s.observed_modified_at, a.first_seen_at)"

        // The volume root has a null relative path in MediaStore; FolderRef calls it "".
        const val PATH = "COALESCE(s.relative_path, '')"

        /** Leaves out the sources in the hidden places: the device's are the ones without a service's id. */
        fun shown(hidden: Set<String>): String = buildString {
            if (TimelineQuery.DEVICE in hidden) append(" AND s.provider_item_id IS NOT NULL")
            val accounts = hidden - TimelineQuery.DEVICE
            if (accounts.isNotEmpty()) append(" AND s.volume_id NOT IN (${accounts.joinToString { "?" }})")
        }

        fun shownArgs(hidden: Set<String>): Array<Any> = (hidden - TimelineQuery.DEVICE).toTypedArray()

        /** An album joins its items for their order; the album id is the only placeholder here. */
        fun from(query: TimelineQuery): String = "$FROM${album(query)} ${nearest(query)}"

        private fun album(query: TimelineQuery): String =
            if (query.albumId != null) " JOIN album_items ai ON ai.asset_id = a.asset_id AND ai.album_id = ?" else ""

        fun fromArgs(query: TimelineQuery): Array<Any> = listOfNotNull(query.albumId).toTypedArray()

        fun where(query: TimelineQuery): String = buildString {
            // The places the filters use: the one shown, and with the guesses also a guessed one.
            val places = if (query.placesIncludeInferred) "(($SHOWN) OR $GUESS)" else "($SHOWN)"
            append("WHERE s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL")
            if (query.kind != null) append(" AND a.media_kind = ?")
            if (query.favoritesOnly) append(" AND r.is_favorite = 1")
            append(HAS_TAG.repeat(query.tagIds.size))
            if (query.folder != null) append(" AND s.volume_id = ? AND $PATH = ?")
            repeat(query.excludedFolders.size) { append(" AND NOT (s.volume_id = ? AND $PATH = ?)") }
            append(shown(query.hiddenSources))
            if (query.area != null) {
                append(
                    " AND EXISTS (SELECT 1 FROM location_evidence le WHERE le.asset_id = a.asset_id AND $places" +
                        " AND le.latitude BETWEEN ? AND ? AND le.longitude BETWEEN ? AND ?)",
                )
            }
            if (query.takenFromMs != null) append(" AND $TIME >= ?")
            if (query.takenUntilMs != null) append(" AND $TIME < ?")
            // In the device's days, and before this year, so today's own photos stay out.
            if (query.onThisDay != null) {
                append(" AND strftime('%m-%d', $TIME / 1000, 'unixepoch', 'localtime') = ?")
                append(" AND strftime('%Y', $TIME / 1000, 'unixepoch', 'localtime') < strftime('%Y', 'now', 'localtime')")
            }
            if (query.minRating != null) append(" AND COALESCE(r.rating, 0) >= ?")
            when (query.located) {
                true -> append(" AND ${hasLocation(places)}")
                false -> append(" AND NOT ${hasLocation(places)}")
                null -> Unit
            }
            // A part is the whole name, its first part or its last one, as the names are "town, prefecture".
            if (query.place != null) {
                append(
                    " AND EXISTS (SELECT 1 FROM location_evidence le WHERE le.asset_id = a.asset_id AND $places" +
                        " AND (le.place_text = ? OR le.place_text LIKE ? || ', %' OR le.place_text LIKE '%, ' || ?))",
                )
            }
        }

        /** In the order of the placeholders in [where]. */
        fun args(query: TimelineQuery): Array<Any> = buildList {
            query.kind?.let { add(it.name) }
            addAll(query.tagIds)
            query.folder?.let { add(it.volumeId); add(it.relativePath) }
            query.excludedFolders.forEach { add(it.volumeId); add(it.relativePath) }
            addAll(shownArgs(query.hiddenSources))
            query.area?.let { add(it.south); add(it.north); add(it.west); add(it.east) }
            query.takenFromMs?.let { add(it) }
            query.takenUntilMs?.let { add(it) }
            query.onThisDay?.let { add("%02d-%02d".format(it.monthValue, it.dayOfMonth)) }
            query.minRating?.let { add(it) }
            query.place?.let { add(it); add(it); add(it) }
        }.toTypedArray()

        /** The asset id breaks ties in the same direction, so pages never overlap or skip. */
        fun orderBy(query: TimelineQuery): String {
            if (query.albumId != null) return "ai.sort_order ASC, a.asset_id ASC"
            val key = when (query.sortKey) {
                TimelineSortKey.TAKEN -> TIME
                TimelineSortKey.NAME -> "s.display_name COLLATE NOCASE"
                TimelineSortKey.SIZE -> "s.file_size_bytes"
                TimelineSortKey.RATING -> "COALESCE(r.rating, 0)"
                // A file without a place sorts last either way.
                TimelineSortKey.DISTANCE -> if (query.near != null) "COALESCE(n.d, ${if (query.descending) "-1" else "1e18"})" else TIME
            }
            val direction = if (query.descending) "DESC" else "ASC"
            return "$key $direction, a.asset_id $direction"
        }

        /** Where the distance order measures from; null in any other order. */
        fun measured(query: TimelineQuery): GeoPoint? = query.near.takeIf { query.sortKey == TimelineSortKey.DISTANCE }

        /**
         * Joins as `n.d` the squared distance on a flat map, in degrees of latitude, from [TimelineQuery.near] to the nearest
         * place the order may use; null without one. It orders places as the true distance does at the sizes a photo library
         * spans, and the numbers are the app's own, so they go into the SQL as text. Worked out in one pass over the places,
         * since once per file and again to sort them takes seconds in a large library. [only] is how many asset ids, given
         * as placeholders, to stay within; null for every file.
         */
        fun nearest(query: TimelineQuery, only: Int? = null): String {
            val near = measured(query) ?: return ""
            val scale = Math.cos(Math.toRadians(near.latitude))
            val lat = near.latitude.toString()
            val lon = near.longitude.toString()
            val which = if (query.nearIncludesInferred) "(($SHOWN) OR $GUESS)" else "($SHOWN)"
            val within = only?.let { " AND le.asset_id IN (${List(it) { "?" }.joinToString()})" }.orEmpty()
            return "LEFT JOIN (SELECT le.asset_id AS id, MIN((le.latitude - $lat) * (le.latitude - $lat) + (le.longitude - $lon) * (le.longitude - $lon) * $scale * $scale) AS d " +
                "FROM location_evidence le WHERE le.latitude IS NOT NULL AND $which$within GROUP BY le.asset_id) n ON n.id = a.asset_id"
        }

        /** The distance column of a row, from [nearest]: filled only when sorted by distance. */
        fun distanceColumn(query: TimelineQuery): String = if (measured(query) != null) "n.d" else "NULL"

        /** Degrees of latitude to km; SQLite on Android has no square root, so it is taken here. */
        fun km(squared: Double): Double = Math.sqrt(squared) * KM_PER_DEGREE

        private const val KM_PER_DEGREE = 111.32
    }
}
