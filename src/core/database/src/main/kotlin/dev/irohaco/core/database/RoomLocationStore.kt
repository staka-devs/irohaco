package dev.irohaco.core.database

import dev.irohaco.core.domain.GeoBounds
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import dev.irohaco.core.contracts.FieldEdit
import dev.irohaco.core.contracts.HistoryCandidate
import dev.irohaco.core.contracts.HistoryReview
import dev.irohaco.core.contracts.InferredPlace
import dev.irohaco.core.contracts.KnownPlace
import dev.irohaco.core.contracts.LocatedAsset
import dev.irohaco.core.contracts.LocationHistoryStore
import dev.irohaco.core.contracts.LocationStore
import dev.irohaco.core.contracts.PlaceEvidenceStore
import dev.irohaco.core.contracts.PlaceMatch
import dev.irohaco.core.contracts.TimedPoint
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

@Dao
interface LocationDao {
    @Query(
        """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, MIN(s.content_uri) AS contentUri,
           COALESCE(MAX(s.observed_taken_at), MAX(s.observed_modified_at), a.first_seen_at) AS sortTimeMs, MIN(s.mime_type) AS mimeType
           FROM media_assets a JOIN media_sources s ON s.asset_id = a.asset_id
           WHERE s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL
             AND NOT EXISTS (SELECT 1 FROM location_evidence le WHERE le.asset_id = a.asset_id AND le.evidence_source = 'EXIF')
           GROUP BY a.asset_id LIMIT :limit""",
    )
    suspend fun unindexed(limit: Int): List<TimelineRow>

    @Query("DELETE FROM location_evidence WHERE asset_id = :assetId AND evidence_source = 'EXIF'")
    suspend fun deleteExif(assetId: String)

    @Query("SELECT COUNT(*) FROM location_evidence WHERE asset_id = :assetId AND evidence_source = 'EXIF'")
    suspend fun exifCount(assetId: String): Int

    @Query(
        """INSERT INTO location_evidence(evidence_id, asset_id, evidence_source, evidence_status, latitude, longitude, place_text, confidence, explanation)
           VALUES (:evidenceId, :assetId, 'EXIF', :status, :latitude, :longitude, NULL, :confidence, '')""",
    )
    suspend fun insertExif(evidenceId: String, assetId: String, status: String, latitude: Double?, longitude: Double?, confidence: Double?)

    @Transaction
    suspend fun recordExif(evidenceId: String, assetId: String, point: GeoPoint?) {
        if (exifCount(assetId) > 0) return
        if (point == null) {
            insertExif(evidenceId, assetId, "UNKNOWN", null, null, null)
        } else {
            insertExif(evidenceId, assetId, "CONFIRMED", point.latitude, point.longitude, 1.0)
        }
    }

    @Query(
        """SELECT le.asset_id AS assetId, le.latitude AS latitude, le.longitude AS longitude, MIN(s.content_uri) AS contentUri, $TAKEN AS timeMs, le.place_text AS placeName
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id JOIN media_sources s ON s.asset_id = a.asset_id
           WHERE $SHOWN AND s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL
           GROUP BY le.asset_id
           ORDER BY $TAKEN DESC""",
    )
    suspend fun located(): List<LocatedRow>

    // A file whose place the user set or cleared, or whose own GPS is read, is never shown at a guess.
    @Query(
        """SELECT le.asset_id AS assetId, le.latitude AS latitude, le.longitude AS longitude, MIN(s.content_uri) AS contentUri, $TAKEN AS timeMs, le.place_text AS placeName
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id JOIN media_sources s ON s.asset_id = a.asset_id
           WHERE le.evidence_id = (SELECT g.evidence_id FROM location_evidence g WHERE g.asset_id = le.asset_id AND g.evidence_status = 'CANDIDATE'
                   AND g.evidence_source IN ('NEARBY_MEDIA', 'LOCATION_HISTORY') ORDER BY g.confidence DESC LIMIT 1)
             AND le.latitude IS NOT NULL AND s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL
             AND NOT EXISTS (SELECT 1 FROM location_evidence x WHERE x.asset_id = le.asset_id
                   AND (x.evidence_source = 'USER' OR (x.evidence_source = 'EXIF' AND x.evidence_status = 'CONFIRMED')))
           GROUP BY le.asset_id""",
    )
    suspend fun guessed(): List<LocatedRow>

    @Transaction
    suspend fun recordExifAll(points: Map<String, GeoPoint?>, newId: () -> String) {
        points.forEach { (assetId, point) -> recordExif(newId(), assetId, point) }
    }

    // An empty name marks an area looked up without a result (NamePlaces); the viewer asks again for its own file.
    @Query("SELECT le.place_text FROM location_evidence le WHERE le.asset_id = :assetId AND $SHOWN AND le.place_text IS NOT NULL AND le.place_text <> '' LIMIT 1")
    suspend fun placeName(assetId: String): String?

    @Query("UPDATE location_evidence SET place_text = :name WHERE evidence_id IN (SELECT le.evidence_id FROM location_evidence le WHERE le.asset_id = :assetId AND $SHOWN)")
    suspend fun setPlaceName(assetId: String, name: String)

    @Query(
        """SELECT ROUND(le.latitude, 2) AS latitude, ROUND(le.longitude, 2) AS longitude FROM location_evidence le
           WHERE (($SHOWN) OR $HISTORY_CANDIDATE) AND le.place_text IS NULL
           GROUP BY ROUND(le.latitude, 2), ROUND(le.longitude, 2) LIMIT :limit""",
    )
    suspend fun unnamedAreas(limit: Int): List<AreaRow>

    @Query(
        """UPDATE location_evidence SET place_text = :name WHERE evidence_id IN
             (SELECT le.evidence_id FROM location_evidence le WHERE (($SHOWN) OR $HISTORY_CANDIDATE) AND le.place_text IS NULL
                AND ROUND(le.latitude, 2) = :latitude AND ROUND(le.longitude, 2) = :longitude)""",
    )
    suspend fun nameArea(latitude: Double, longitude: Double, name: String)

    @Query(
        """SELECT le.asset_id AS assetId, $TAKEN AS timeMs, le.latitude AS latitude, le.longitude AS longitude, le.place_text AS placeName
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id JOIN media_sources s ON s.asset_id = a.asset_id
           WHERE $SHOWN AND s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL
           GROUP BY le.asset_id""",
    )
    suspend fun locatedTimes(): List<TimedRow>

    @Query(
        """SELECT le.asset_id AS assetId, $TAKEN AS timeMs
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id JOIN media_sources s ON s.asset_id = a.asset_id
           WHERE le.evidence_source = 'EXIF' AND le.evidence_status = 'UNKNOWN' AND s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL
             AND NOT EXISTS (SELECT 1 FROM location_evidence u WHERE u.asset_id = le.asset_id AND u.evidence_source = 'USER')
           GROUP BY le.asset_id""",
    )
    suspend fun unlocatedTimes(): List<AssetTime>

    @Query(
        """DELETE FROM location_evidence_support WHERE evidence_id IN
             (SELECT evidence_id FROM location_evidence WHERE evidence_source = 'NEARBY_MEDIA' AND evidence_status = 'CANDIDATE')""",
    )
    suspend fun deleteInferredSupport()

    @Query("DELETE FROM location_evidence WHERE evidence_source = 'NEARBY_MEDIA' AND evidence_status = 'CANDIDATE'")
    suspend fun deleteInferred()

    @Query(
        """INSERT INTO location_evidence(evidence_id, asset_id, evidence_source, evidence_status, latitude, longitude, place_text, confidence, explanation)
           SELECT 'near:' || :assetId, :assetId, 'NEARBY_MEDIA', 'CANDIDATE', :latitude, :longitude, :placeName, :confidence, 'Taken close in time to a located photo'
           WHERE NOT EXISTS (SELECT 1 FROM location_evidence le WHERE le.asset_id = :assetId AND $HISTORY_CANDIDATE)""",
    )
    suspend fun insertInferred(assetId: String, latitude: Double, longitude: Double, placeName: String?, confidence: Double)

    @Query(
        """INSERT INTO location_evidence_support(evidence_id, supporting_asset_id) SELECT 'near:' || :assetId, :supportAssetId
           WHERE EXISTS (SELECT 1 FROM location_evidence WHERE evidence_id = 'near:' || :assetId)""",
    )
    suspend fun insertSupport(assetId: String, supportAssetId: String)

    @Transaction
    suspend fun replaceInferred(places: List<InferredPlace>) {
        deleteInferredSupport()
        deleteInferred()
        places.forEach {
            insertInferred(it.assetId, it.point.latitude, it.point.longitude, it.placeName, it.confidence)
            insertSupport(it.assetId, it.supportAssetId)
        }
    }

    @Query(
        """SELECT DISTINCT le.place_text FROM location_evidence le WHERE le.place_text IS NOT NULL AND le.place_text <> ''
             AND (($SHOWN) OR (:includeInferred AND $GUESS))""",
    )
    suspend fun placeNames(includeInferred: Boolean): List<String>

    @Query(
        """SELECT le.place_text AS name, COUNT(DISTINCT le.asset_id) AS count
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id
           WHERE le.place_text IS NOT NULL AND le.place_text <> '' AND a.tombstoned_at IS NULL
             AND (($SHOWN) OR (:includeInferred AND $GUESS))
           GROUP BY le.place_text""",
    )
    suspend fun placeCounts(includeInferred: Boolean): List<PlaceCountRow>

    // A part is the whole name, its first part or its last one, as the names are "town, prefecture".
    @Query(
        """SELECT DISTINCT le.asset_id FROM location_evidence le
           WHERE (le.place_text = :place OR le.place_text LIKE :place || ', %' OR le.place_text LIKE '%, ' || :place)
             AND (($SHOWN) OR (:includeInferred AND $GUESS))""",
    )
    suspend fun assetsAt(place: String, includeInferred: Boolean): List<String>

    @Query(
        """SELECT DISTINCT le.asset_id FROM location_evidence le
           WHERE le.latitude BETWEEN :south AND :north AND le.longitude BETWEEN :west AND :east
             AND (($SHOWN) OR (:includeInferred AND $GUESS))""",
    )
    suspend fun assetsIn(south: Double, west: Double, north: Double, east: Double, includeInferred: Boolean): List<String>

    @Query("DELETE FROM location_evidence WHERE asset_id = :assetId AND evidence_source = 'USER'")
    suspend fun deleteUser(assetId: String)

    @Query("DELETE FROM location_evidence_support WHERE evidence_id = 'near:' || :assetId")
    suspend fun deleteInferredSupport(assetId: String)

    @Query("DELETE FROM location_evidence WHERE evidence_id = 'near:' || :assetId")
    suspend fun deleteInferred(assetId: String)

    // An UNKNOWN row without a point is the user removing the location, even when the file has GPS.
    @Query(
        """INSERT INTO location_evidence(evidence_id, asset_id, evidence_source, evidence_status, latitude, longitude, place_text, confidence, explanation)
           VALUES ('user:' || :assetId, :assetId, 'USER', :status, :latitude, :longitude, NULL, NULL, '')""",
    )
    suspend fun insertUser(assetId: String, status: String, latitude: Double?, longitude: Double?)

    /** The user's location replaces the file's and any guess (MET-002); null goes back to the file's. */
    @Transaction
    suspend fun setUser(assetId: String, edit: FieldEdit<GeoPoint>?) {
        deleteUser(assetId)
        if (edit == null) return
        deleteInferredSupport(assetId)
        deleteInferred(assetId)
        val point = (edit as? FieldEdit.Set)?.value
        insertUser(assetId, if (point == null) "UNKNOWN" else "CONFIRMED", point?.latitude, point?.longitude)
    }

    @Query(
        """SELECT le.asset_id AS assetId, le.place_text AS placeName, le.evidence_source <> 'EXIF' AS inferred, le.evidence_source = 'LOCATION_HISTORY' AS history
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id
           WHERE le.place_text IN (:names) AND a.tombstoned_at IS NULL
             AND EXISTS (SELECT 1 FROM media_sources s WHERE s.asset_id = a.asset_id AND +s.access_state = 'AVAILABLE')
             AND (($SHOWN) OR (:includeInferred AND $GUESS))
           ORDER BY inferred, le.confidence DESC LIMIT :limit""",
    )
    suspend fun filesAt(names: List<String>, includeInferred: Boolean, limit: Int): List<PlaceMatch>

    @Query(
        """SELECT le.asset_id AS assetId, le.place_text AS placeName, $GUESS AS inferred, le.evidence_source = 'LOCATION_HISTORY' AS history
           FROM location_evidence le
           WHERE le.asset_id IN (:assetIds) AND le.place_text IS NOT NULL AND le.place_text <> '' AND (($SHOWN) OR $GUESS)
           ORDER BY inferred, le.confidence DESC""",
    )
    suspend fun placesOf(assetIds: List<String>): List<PlaceMatch>

    @Query("DELETE FROM location_evidence WHERE evidence_source = 'LOCATION_HISTORY' AND evidence_status = 'CANDIDATE'")
    suspend fun deleteHistoryCandidates()

    // OR IGNORE: a file the user already confirmed or rejected keeps its row and that decision.
    @Query(
        """INSERT OR IGNORE INTO location_evidence(evidence_id, asset_id, evidence_source, evidence_status, latitude, longitude, place_text, confidence, explanation)
           VALUES ('hist:' || :assetId, :assetId, 'LOCATION_HISTORY', 'CANDIDATE', :latitude, :longitude, :placeName, :confidence, 'From the location history')""",
    )
    suspend fun insertHistory(assetId: String, latitude: Double, longitude: Double, placeName: String?, confidence: Double)

    @Query(
        """DELETE FROM location_evidence_support WHERE evidence_id IN
             (SELECT 'near:' || le.asset_id FROM location_evidence le WHERE $HISTORY_CANDIDATE)""",
    )
    suspend fun deleteSupportUnderHistory()

    @Query(
        """DELETE FROM location_evidence WHERE evidence_source = 'NEARBY_MEDIA'
             AND asset_id IN (SELECT le.asset_id FROM location_evidence le WHERE $HISTORY_CANDIDATE)""",
    )
    suspend fun deleteInferredUnderHistory()

    /** A history candidate replaces the guess from nearby photos for its file (ADR-0029). */
    @Transaction
    suspend fun replaceHistory(candidates: List<HistoryCandidate>) {
        deleteHistoryCandidates()
        candidates.forEach { insertHistory(it.assetId, it.point.latitude, it.point.longitude, it.placeName, it.confidence) }
        deleteSupportUnderHistory()
        deleteInferredUnderHistory()
    }

    /**
     * Thousands of rows take more than one cursor window, and a write between two windows once left a row
     * missing and crashed the read; a transaction keeps all the windows on one snapshot.
     */
    @Transaction
    @Query("$UNDECIDED GROUP BY le.asset_id ORDER BY sortTimeMs DESC")
    fun undecided(): Flow<List<HistoryRow>>

    @Query("$UNDECIDED AND le.asset_id = :assetId GROUP BY le.asset_id")
    fun undecided(assetId: String): Flow<HistoryRow?>

    @Query("UPDATE location_evidence SET evidence_status = :status WHERE evidence_source = 'LOCATION_HISTORY' AND asset_id IN (:assetIds)")
    suspend fun decide(assetIds: List<String>, status: String)

    @Transaction
    @Query(
        """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, MIN(s.content_uri) AS contentUri, $TAKEN AS sortTimeMs, MIN(s.mime_type) AS mimeType
           FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id JOIN media_sources s ON s.asset_id = a.asset_id
           WHERE le.evidence_source = 'EXIF' AND le.evidence_status = 'UNKNOWN' AND s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL
             AND NOT EXISTS (SELECT 1 FROM location_evidence u WHERE u.asset_id = le.asset_id
               AND (u.evidence_source = 'USER' OR (u.evidence_source = 'LOCATION_HISTORY' AND u.evidence_status = 'CANDIDATE')))
           GROUP BY le.asset_id
           ORDER BY sortTimeMs DESC""",
    )
    fun unmatched(): Flow<List<ItemRow>>

    @Query(
        """SELECT le.place_text AS name, AVG(le.latitude) AS latitude, AVG(le.longitude) AS longitude, COUNT(DISTINCT le.asset_id) AS count
           FROM location_evidence le WHERE ($SHOWN) AND le.place_text IS NOT NULL AND le.place_text <> ''
           GROUP BY le.place_text ORDER BY count DESC, name""",
    )
    fun knownPlaces(): Flow<List<KnownPlaceRow>>
}

data class HistoryRow(
    val assetId: String,
    val mediaKind: String,
    val contentUri: String,
    val sortTimeMs: Long,
    val mimeType: String?,
    val latitude: Double,
    val longitude: Double,
    val placeName: String?,
    val confidence: Double,
)

data class LocatedRow(val assetId: String, val latitude: Double, val longitude: Double, val contentUri: String, val timeMs: Long, val placeName: String?)

data class AreaRow(val latitude: Double, val longitude: Double)

data class TimedRow(val assetId: String, val timeMs: Long, val latitude: Double, val longitude: Double, val placeName: String?)

data class AssetTime(val assetId: String, val timeMs: Long)

data class ItemRow(val assetId: String, val mediaKind: String, val contentUri: String, val sortTimeMs: Long, val mimeType: String?)

data class PlaceCountRow(val name: String, val count: Int)

data class KnownPlaceRow(val name: String, val latitude: Double, val longitude: Double, val count: Int)

/** Capture time, else modified time, else when the catalog first saw the file: the timeline's order. */
private const val TAKEN = "COALESCE($EDITED_TAKEN, MAX(s.observed_taken_at), MAX(s.observed_modified_at), a.first_seen_at)"

/** The location the app shows for `le`'s asset: the user's, else the file's (MET-005). */
internal const val SHOWN =
    "le.evidence_status = 'CONFIRMED' AND (le.evidence_source = 'USER' OR (le.evidence_source = 'EXIF' " +
        "AND NOT EXISTS (SELECT 1 FROM location_evidence u WHERE u.asset_id = le.asset_id AND u.evidence_source = 'USER')))"

/** A place from the location history the user has not decided on yet (ADR-0029). */
private const val HISTORY_CANDIDATE = "(le.evidence_source = 'LOCATION_HISTORY' AND le.evidence_status = 'CANDIDATE')"

private const val UNDECIDED =
    """SELECT a.asset_id AS assetId, a.media_kind AS mediaKind, MIN(s.content_uri) AS contentUri, $TAKEN AS sortTimeMs,
         MIN(s.mime_type) AS mimeType, le.latitude AS latitude, le.longitude AS longitude, le.place_text AS placeName, le.confidence AS confidence
       FROM location_evidence le JOIN media_assets a ON a.asset_id = le.asset_id JOIN media_sources s ON s.asset_id = a.asset_id
       WHERE $HISTORY_CANDIDATE AND s.access_state = 'AVAILABLE' AND a.tombstoned_at IS NULL"""

/** A place guessed for a file without GPS: from nearby photos, or from the location history (SRCH-003, #174). */
internal const val GUESS = "(le.evidence_status = 'CANDIDATE' AND le.evidence_source IN ('NEARBY_MEDIA', 'LOCATION_HISTORY'))"

/** EXIF and video GPS in `location_evidence`, source EXIF (PRD GAL-017). A file without GPS is kept as UNKNOWN. */
class RoomLocationStore(private val db: IrohacoDatabase, private val newId: () -> String = { UUID.randomUUID().toString() }) : LocationStore, PlaceEvidenceStore, LocationHistoryStore {
    private val dao get() = db.locationDao()

    override suspend fun unindexed(limit: Int): List<TimelineItem> =
        dao.unindexed(limit).map { TimelineItem(it.assetId, MediaKind.valueOf(it.mediaKind), it.contentUri, it.sortTimeMs, it.mimeType) }

    override suspend fun recordExif(assetId: String, point: GeoPoint?) = dao.recordExif(newId(), assetId, point)

    override suspend fun recordExif(points: Map<String, GeoPoint?>) = dao.recordExifAll(points, newId)

    /** Newest first, so a map marker can show its group's newest photo. */
    override suspend fun located(): List<LocatedAsset> =
        dao.located().map { LocatedAsset(it.assetId, GeoPoint(it.latitude, it.longitude), it.contentUri, it.timeMs, it.placeName) }

    override suspend fun guessed(): List<LocatedAsset> =
        dao.guessed().map { LocatedAsset(it.assetId, GeoPoint(it.latitude, it.longitude), it.contentUri, it.timeMs, it.placeName) }

    override suspend fun placeName(assetId: String): String? = dao.placeName(assetId)

    override suspend fun setPlaceName(assetId: String, name: String) = dao.setPlaceName(assetId, name)

    override fun changes(): Flow<Unit> =
        db.invalidationTracker.createFlow("location_evidence", "media_sources", "media_assets", "metadata_override_values", emitInitialState = true).map { }

    override suspend fun unnamedAreas(limit: Int) = dao.unnamedAreas(limit).map { GeoPoint(it.latitude, it.longitude) }

    override suspend fun nameArea(area: GeoPoint, name: String) = dao.nameArea(area.latitude, area.longitude, name)

    override suspend fun locatedTimes() = dao.locatedTimes().map { TimedPoint(it.assetId, it.timeMs, GeoPoint(it.latitude, it.longitude), it.placeName) }

    override suspend fun unlocatedTimes() = dao.unlocatedTimes().map { it.assetId to it.timeMs }

    override suspend fun replaceInferred(places: List<InferredPlace>) = dao.replaceInferred(places)

    override suspend fun placeNames(includeInferred: Boolean) = dao.placeNames(includeInferred)

    override suspend fun placeCounts(includeInferred: Boolean) = dao.placeCounts(includeInferred).associate { it.name to it.count }

    override suspend fun assetsAt(place: String, includeInferred: Boolean) = dao.assetsAt(place, includeInferred).toSet()

    override suspend fun assetsIn(area: GeoBounds, includeInferred: Boolean) =
        dao.assetsIn(area.south, area.west, area.north, area.east, includeInferred).toSet()

    override suspend fun filesAt(names: Collection<String>, includeInferred: Boolean, limit: Int) =
        dao.filesAt(names.toList(), includeInferred, limit)

    override suspend fun placesOf(assetIds: Collection<String>) =
        if (assetIds.isEmpty()) emptyMap() else dao.placesOf(assetIds.toList()).groupBy { it.assetId }.mapValues { it.value.first() }

    override suspend fun replaceHistory(candidates: List<HistoryCandidate>) = dao.replaceHistory(candidates)

    override fun undecided(): Flow<List<HistoryReview>> = dao.undecided().map { rows -> rows.map { it.review() } }

    override fun undecided(assetId: String): Flow<HistoryReview?> = dao.undecided(assetId).map { it?.review() }

    override fun unmatched(): Flow<List<TimelineItem>> = dao.unmatched().map { rows ->
        rows.map { TimelineItem(it.assetId, MediaKind.valueOf(it.mediaKind), it.contentUri, it.sortTimeMs, it.mimeType) }
    }

    override fun knownPlaces(): Flow<List<KnownPlace>> = dao.knownPlaces().map { rows -> rows.map { KnownPlace(it.name, GeoPoint(it.latitude, it.longitude), it.count) } }

    private fun HistoryRow.review() =
        HistoryReview(TimelineItem(assetId, MediaKind.valueOf(mediaKind), contentUri, sortTimeMs, mimeType), GeoPoint(latitude, longitude), placeName, confidence)

    override suspend fun decide(assetIds: List<String>, confirmed: Boolean) = dao.decide(assetIds, if (confirmed) "CONFIRMED" else "REJECTED")
}
