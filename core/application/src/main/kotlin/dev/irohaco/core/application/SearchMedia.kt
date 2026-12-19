package dev.irohaco.core.application

import dev.irohaco.core.domain.GeoBounds
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EmbeddingSpace
import dev.irohaco.core.contracts.MediaAccessCheck
import dev.irohaco.core.contracts.MediaItems
import dev.irohaco.core.contracts.ModelLoadException
import dev.irohaco.core.contracts.ModelNotInstalledException
import dev.irohaco.core.contracts.PlaceMatch
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.SpaceState
import dev.irohaco.core.contracts.TextMatch
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Why a result matched (SRCH-004); shown under it. */
enum class Evidence { MEANING, TEXT, MEMO, PLACE, PLACE_INFERRED, PLACE_HISTORY }

/**
 * One photo, or one scene of a video at [timestampMs] (SRCH-002), with what matched. [ranks] holds
 * where each searched space placed it (space id to rank from 1), for comparing models (SRCH-005), and
 * [similarities] its cosine similarity there; similarities of different spaces are never compared.
 */
data class SearchHit(
    val item: TimelineItem,
    val timestampMs: Long?,
    val evidence: Set<Evidence>,
    val text: String?,
    val ranks: Map<String, Int> = emptyMap(),
    val similarities: Map<String, Float> = emptyMap(),
)

/** A space on the model switch. */
data class SpaceChoice(val space: EmbeddingSpace, val coverage: Float?)

/**
 * What a search found. [searched] lists the spaces that answered by meaning, each with how much of the
 * library it covers (SRCH-006); [meaningUnavailable] is true when no index or model could answer.
 */
data class SearchResults(
    val hits: List<SearchHit>,
    val searched: List<SpaceChoice>,
    val meaningUnavailable: Boolean,
    /** The place the query names, as the place search found it (#203); null when it names none. */
    val place: String? = null,
)

/**
 * The search screen's one entry (SRCH-001, SRCH-002, SRCH-004〜006): by meaning in one space or, when
 * comparing, in every space, and by the text in photos and frames. The rankings are fused by rank
 * (RRF), never by adding similarities, which mean nothing across spaces (ARCHITECTURE §7.2).
 */
class SearchMedia(
    private val meaning: SearchByMeaning,
    private val text: SearchText,
    private val items: MediaItems,
    /** A file whose access was taken away since the last sync is left out too (ADR-0009). */
    private val access: MediaAccessCheck,
    /** Files at a place the query names (SRCH-003); null leaves place names out. */
    private val places: SearchPlaces? = null,
    /** Files in the folders hidden from the timeline, which search leaves out too (GAL-002). */
    private val hidden: suspend () -> Set<String> = { emptySet() },
) {
    /** The spaces to pick from; one still being built carries how much it covers (AC-005). */
    fun spaces(): Flow<List<SpaceChoice>> = meaning.spaces().map { spaces ->
        spaces.map { SpaceChoice(it, if (it.state in BUILDING) meaning.coverage(it.spaceId) else null) }
    }

    /** What the index covers; the coverage in a result is of the target at the time of the search. */
    val indexTarget: Flow<Set<String>?> get() = meaning.folders

    suspend fun setDefault(spaceId: String) = meaning.setDefault(spaceId)

    /** Loads the model the query will need, while the user types. */
    suspend fun warmUp() = meaning.warmUp()

    suspend operator fun invoke(
        query: String,
        spaceId: String? = null,
        byMeaning: Boolean = true,
        byText: Boolean = true,
        kind: MediaKind? = null,
        compare: Boolean = false,
        /** Search memos, by their text and their meaning (ANN-002). */
        byMemo: Boolean = true,
        filters: SearchFilters = SearchFilters(),
        /** Places guessed from photos taken near in time count too (`include_inferred`); else only GPS (`confirmed_only`). */
        includeInferredPlaces: Boolean = true,
    ): SearchResults = coroutineScope {
        // Each part reads the database on its own, so they run side by side: the search waits for the slowest, not their sum.
        val hiddenNow = async { hidden() }
        val placesFound = async { places?.invoke(query, includeInferredPlaces).orEmpty() }
        val chosenNow = async { chosen(filters, includeInferredPlaces) }
        val textsFound = async { if (byText || byMemo) text(query).filter { if (it.fromMemo) byMemo else byText } else emptyList() }
        val meantFound = async {
            // Narrowed to a place, its name says nothing more about what is in the photo: "大阪 花火" looks for 花火.
            val placeWord = filters.place?.let { place ->
                placesFound.await().firstNotNullOfOrNull { SearchPlaces.mentionedPart(query, it.placeName) }?.takeIf { it in place }
            }
            val asked = placeWord?.let { SearchPlaces.without(query, it).ifBlank { query } } ?: query
            if (byMeaning) meaningOrEmpty { if (compare) meaning.compare(asked) else listOfNotNull(meaning(asked, spaceId)) } else emptyList()
        }
        val atPlaces = placesFound.await()
        // A place the query names is only offered: the user narrows to it, the query does not on its own.
        val named = atPlaces.firstNotNullOfOrNull { SearchPlaces.mentionedName(query, it.placeName) }
        val chosen = chosenNow.await()
        val meant = meantFound.await()
        val results = fuse(meant.map { it.copy(hits = it.hits.filter { hit -> byMemo || !hit.fromMemo }) }, textsFound.await(), kind, filters, meaningAsked = byMeaning, atPlaces, hiddenNow.await())
        results.copy(
            hits = results.hits.filter { chosen == null || it.item.assetId in chosen },
            place = named.takeIf { filters.place == null && filters.area == null },
        )
    }

    /** The files at the place and inside the area the user chose; null when neither is chosen. */
    private suspend fun chosen(filters: SearchFilters, includeInferred: Boolean): Set<String>? {
        val at = filters.place?.let { places?.at(it, includeInferred) }
        val inside = filters.area?.let { places?.within(it, includeInferred) }
        return if (at != null && inside != null) at intersect inside else at ?: inside
    }

    /** Photos and video scenes like [assetId] (SRCH-001), under the same conditions as a search. */
    suspend fun similar(assetId: String, spaceId: String? = null, kind: MediaKind? = null, filters: SearchFilters = SearchFilters()): SearchResults {
        val meant = meaningOrEmpty { listOfNotNull(meaning.similar(assetId, spaceId)) }
        val chosen = chosen(filters, includeInferred = true)
        return fuse(meant, emptyList(), kind, filters, meaningAsked = true).let { results -> results.copy(hits = results.hits.filter { chosen == null || it.item.assetId in chosen }) }
    }

    /** Every place with its number of files, for choosing one to narrow by. */
    suspend fun placeCounts(includeInferred: Boolean): Map<String, Int> = places?.counts(includeInferred).orEmpty()

    /** The place [text] names, as a part of a known place name; null when it names none. */
    suspend fun placeNamed(text: String): String? = places?.named(text, includeInferred = true)

    private suspend fun fuse(
        meant: List<MeaningResult>,
        texts: List<TextMatch>,
        kind: MediaKind?,
        filters: SearchFilters,
        meaningAsked: Boolean,
        atPlaces: List<PlaceMatch> = emptyList(),
        hiddenNow: Set<String>? = null,
    ): SearchResults {
        val fused = LinkedHashMap<Pair<String, Long?>, Fused>()
        meant.forEach { result ->
            result.hits.forEachIndexed { rank, hit ->
                val evidence = if (hit.fromMemo) Evidence.MEMO else Evidence.MEANING
                fused.getOrPut(hit.assetId to hit.timestampMs) { Fused() }.add(rank, evidence, null, result.space.spaceId, hit.similarity)
            }
        }
        atPlaces.forEachIndexed { rank, hit ->
            fused.getOrPut(hit.assetId to null) { Fused() }.add(rank, if (hit.history) Evidence.PLACE_HISTORY else if (hit.inferred) Evidence.PLACE_INFERRED else Evidence.PLACE, hit.placeName, null)
        }
        texts.forEachIndexed { rank, hit ->
            fused.getOrPut(hit.assetId to hit.timestampMs) { Fused() }.add(rank, if (hit.fromMemo) Evidence.MEMO else Evidence.TEXT, hit.text, null)
        }
        val hiddenFiles = hiddenNow ?: hidden()
        val ids = fused.keys.map { it.first }.filter { it !in hiddenFiles }
        val found = access.readableNow(items.items(ids, filters.tagIds, filters.favoritesOnly)).associateBy { it.assetId }
        val hits = fused.entries
            .sortedByDescending { it.value.score }
            .mapNotNull { (key, f) ->
                val item = found[key.first]?.takeIf { (kind == null || it.kind == kind) && filters.admits(it) } ?: return@mapNotNull null
                SearchHit(item, key.second, f.evidence, f.text, f.ranks, f.similarities)
            }
            .take(LIMIT)
        return SearchResults(hits, meant.map { SpaceChoice(it.space, it.coverage) }, meaningAsked && meant.isEmpty())
    }

    private suspend fun meaningOrEmpty(search: suspend () -> List<MeaningResult>): List<MeaningResult> = try {
        search()
    } catch (e: ModelNotInstalledException) {
        emptyList()
    } catch (e: ModelLoadException) {
        emptyList() // the gallery and the text search keep working without the model (IST-010)
    } catch (e: RemoteCallException) {
        emptyList()
    } catch (e: EgressDeniedException) {
        emptyList()
    }

    private class Fused {
        var score = 0.0
        val evidence = mutableSetOf<Evidence>()
        var text: String? = null
        val ranks = mutableMapOf<String, Int>()
        val similarities = mutableMapOf<String, Float>()

        fun add(rank: Int, kind: Evidence, matchedText: String?, spaceId: String?, similarity: Float? = null) {
            // A photo and its memo can both match in one space; the better rank, which comes first, stands for both.
            if (spaceId == null || spaceId !in ranks) score += 1.0 / (RRF_K + rank + 1)
            evidence += kind
            if (matchedText != null) text = matchedText
            if (spaceId != null) ranks.merge(spaceId, rank + 1, ::minOf)
            if (spaceId != null && similarity != null) similarities.merge(spaceId, similarity, ::maxOf)
        }
    }

    private companion object {
        /** The usual RRF constant: lower ranks still count, and no single list dominates. */
        const val RRF_K = 60
        const val LIMIT = 200
        val BUILDING = setOf(SpaceState.BUILDING, SpaceState.VERIFYING)
    }
}

/**
 * Conditions besides the query (SRCH-004): the capture time in [fromMs, untilMs) and tags, all of which a file must carry. A file
 * matches them by its capture time, or its modified time when it has none, as the timeline sorts it.
 */
/** [place] is a place name or one of its parts the user chose ("徳島県"); only files there show. */
data class SearchFilters(
    val fromMs: Long? = null,
    val untilMs: Long? = null,
    val tagIds: Set<String> = emptySet(),
    val place: String? = null,
    /** Only files inside this part of the map. */
    val area: GeoBounds? = null,
    val favoritesOnly: Boolean = false,
    /** Only files rated at least this many stars; null has no bound. */
    val minRating: Int? = null,
    /** Only files with a place the app shows (true) or without one (false); null for both. */
    val located: Boolean? = null,
) {
    fun admits(timeMs: Long) = (fromMs == null || timeMs >= fromMs) && (untilMs == null || timeMs < untilMs)

    /** The period, the stars and the place; [favoritesOnly] and the tags are asked of the catalog. */
    fun admits(item: TimelineItem) =
        admits(item.sortTimeMs) && (minRating == null || item.rating >= minRating) && (located == null || item.hasLocation == located)
}
