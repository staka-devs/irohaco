package dev.irohaco.core.contracts

import dev.irohaco.core.domain.GeoBounds
import dev.irohaco.core.domain.GeoPoint
import kotlinx.coroutines.flow.Flow

/** An available photo or video whose file says where it was taken (PRD GAL-017). */
/** [takenMs] is when it was taken, so the map can show a period alone; [placeName] is "city, prefecture" once looked up. */
data class LocatedAsset(val assetId: String, val point: GeoPoint, val contentUri: String = "", val takenMs: Long = 0, val placeName: String? = null)

/** The EXIF and video GPS read into `location_evidence` as source EXIF (GAL-017). */
interface LocationStore {
    /** Available items whose GPS has not been read yet, at most [limit]. */
    suspend fun unindexed(limit: Int): List<TimelineItem>

    /** What the file says: a point, or null when it has none, so it is not read again. */
    suspend fun recordExif(assetId: String, point: GeoPoint?)

    /** Several files in one write, so the map sees one change per batch instead of one per file (M1-33). */
    suspend fun recordExif(points: Map<String, GeoPoint?>) {
        points.forEach { (assetId, point) -> recordExif(assetId, point) }
    }

    /** Every available item with a GPS point from its file. */
    suspend fun located(): List<LocatedAsset>

    /** Every available item with no point of its own, at the best place guessed for it (SRCH-003). */
    suspend fun guessed(): List<LocatedAsset> = emptyList()

    suspend fun placeName(assetId: String): String?

    suspend fun setPlaceName(assetId: String, name: String)

    fun changes(): Flow<Unit>
}

/** Turns a point into a place name; this goes outside the device (ADR-0011). */
fun interface PlaceNames {
    suspend fun nameOf(point: GeoPoint): String?

    /** Places whose name matches [query], best first; none where the service cannot search. */
    suspend fun find(query: String): List<NamedPlace> = emptyList()
}

/** A place a name search found. */
data class NamedPlace(val name: String, val point: GeoPoint)

/**
 * Whether the user allowed the online map (ADR-0011): OpenFreeMap gets the area shown, and the place
 * name service the points asked for. Off until the user turns it on.
 */
interface MapSettings {
    val allowed: Flow<Boolean>

    suspend fun setAllowed(allowed: Boolean)

    /** Whether the map groups photos by prefecture and city instead of by distance; off until the user turns it on. */
    val byPlace: Flow<Boolean>

    suspend fun setByPlace(byPlace: Boolean)
}

/** A located file and when it was taken, for naming places and guessing where nearby photos were taken. */
data class TimedPoint(val assetId: String, val timeMs: Long, val point: GeoPoint, val placeName: String?)

/** A place guessed for a file without GPS, from the located file [supportAssetId] taken near it in time (PRD §6). */
data class InferredPlace(val assetId: String, val point: GeoPoint, val placeName: String?, val confidence: Double, val supportAssetId: String)

/**
 * A file whose place name matched: from its own GPS, or [inferred] from a photo taken near it in time or,
 * when [history] is also set, from the user's location history (#174).
 */
data class PlaceMatch(val assetId: String, val placeName: String, val inferred: Boolean, val history: Boolean = false)

/**
 * Place names and places guessed for files without GPS, in `location_evidence` (PRD §6, SRCH-003).
 * A guess stays a CANDIDATE: nothing here writes to the file's own EXIF (AC-006).
 */
interface PlaceEvidenceStore {
    /** Up to [limit] areas of about 1 km whose GPS points have no place name yet; each is named once. */
    suspend fun unnamedAreas(limit: Int): List<GeoPoint>

    /** Names every unnamed GPS point in the area of [area]; an empty [name] marks it as looked up and not found. */
    suspend fun nameArea(area: GeoPoint, name: String)

    /** Available files with a GPS point from their file, by capture time. */
    suspend fun locatedTimes(): List<TimedPoint>

    /** Available files whose file was read and had no GPS, with their capture time. */
    suspend fun unlocatedTimes(): List<Pair<String, Long>>

    /** Replaces every guess made from nearby photos with [places], in one transaction. */
    suspend fun replaceInferred(places: List<InferredPlace>)

    /** The place names known, from GPS and, with [includeInferred], from guesses. */
    suspend fun placeNames(includeInferred: Boolean): List<String>

    /** Each place name with how many files are there, for choosing a place to narrow by. */
    suspend fun placeCounts(includeInferred: Boolean): Map<String, Int> = placeNames(includeInferred).associateWith { 0 }

    /**
     * Every file at [place]: a whole place name ("三好市, 徳島県") or one of its parts ("徳島県", "三好市"). The
     * filter a user chose, so unlike [filesAt] it has no limit.
     */
    suspend fun assetsAt(place: String, includeInferred: Boolean): Set<String> = emptySet()

    /** Every file whose place is inside [area], the part of the map the user chose; no limit either. */
    suspend fun assetsIn(area: GeoBounds, includeInferred: Boolean): Set<String> = emptySet()

    /** Available files at one of [names], confirmed first, then guesses by confidence. */
    suspend fun filesAt(names: Collection<String>, includeInferred: Boolean, limit: Int): List<PlaceMatch>

    /** The named place of each of [assetIds] that has one: its own or the user's, else the best guess. */
    suspend fun placesOf(assetIds: Collection<String>): Map<String, PlaceMatch>
}

/** A stay or a recorded point of the user's location history, from a `Timeline.json` they exported (#174, ADR-0029). */
sealed interface HistoryEntry {
    data class Visit(val startMs: Long, val endMs: Long, val point: GeoPoint, val placeName: String?) : HistoryEntry

    data class Point(val timeMs: Long, val point: GeoPoint) : HistoryEntry
}

/** Why a file could not be read as a location history; nothing of it is kept. */
class UnreadableHistoryException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { NOT_JSON, UNKNOWN_FORMAT, EMPTY }
}

/** Reads a `Timeline.json` on the device; the file is never sent anywhere (ADR-0029). */
fun interface LocationHistoryReader {
    /**
     * The entries of the new format (`semanticSegments`) or the old Takeout ones (`timelineObjects`, `locations`)
     * that [keep] wants, given each one's time span, so a long history does not fill the memory.
     * Throws [UnreadableHistoryException] for anything else.
     */
    suspend fun read(contentUri: String, keep: (startMs: Long, endMs: Long) -> Boolean): List<HistoryEntry>
}

/** A place for a file without GPS, matched in the location history; it stays a candidate until the user decides. */
data class HistoryCandidate(val assetId: String, val point: GeoPoint, val placeName: String?, val confidence: Double)

/** A candidate with its file, for the user to confirm or reject. */
data class HistoryReview(val item: TimelineItem, val point: GeoPoint, val placeName: String?, val confidence: Double)

/** A place other files already have, with how many files have it, to give to a file without one (#220). */
data class KnownPlace(val name: String, val point: GeoPoint, val count: Int)

/** Candidates from the location history in `location_evidence`, source LOCATION_HISTORY (ADR-0029). */
interface LocationHistoryStore {
    /** Available files whose file was read and had no GPS, with their capture time. */
    suspend fun unlocatedTimes(): List<Pair<String, Long>>

    /**
     * Replaces the candidates of an earlier import with [candidates]. A file the user already confirmed or
     * rejected keeps that decision, and a candidate here replaces a guess from nearby photos.
     */
    suspend fun replaceHistory(candidates: List<HistoryCandidate>)

    /** The candidates not yet decided, by capture time. */
    fun undecided(): Flow<List<HistoryReview>>

    /** The candidate of one file while it is not yet decided. */
    fun undecided(assetId: String): Flow<HistoryReview?>

    /** Marks the candidates of [assetIds] confirmed or rejected; the files themselves stay as they are. */
    suspend fun decide(assetIds: List<String>, confirmed: Boolean)

    /** Available files with no GPS, no place of the user's and no candidate waiting, newest first (#220). */
    fun unmatched(): Flow<List<TimelineItem>>

    /** The named places of files with a place, most used first (#220). */
    fun knownPlaces(): Flow<List<KnownPlace>>
}
