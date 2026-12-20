package dev.irohaco.core.application

import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EmbeddingSpace
import dev.irohaco.core.contracts.ModelLoadException
import dev.irohaco.core.contracts.ModelNotInstalledException
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.SpaceState
import dev.irohaco.core.contracts.VectorHit
import dev.irohaco.core.contracts.VectorSearchStore
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

/** What a search by meaning found, in which space, and how much of the place search shows that space covers (AC-005). */
data class MeaningResult(val space: EmbeddingSpace, val hits: List<VectorHit>, val coverage: Float)

/**
 * Searches by meaning in one embedding space (IDX-006, IDX-007, ADR-0003): the default one, or the one
 * the user picked. A space still being built can be searched, with its coverage shown; vectors of
 * different spaces are never mixed. Each space is queried with the model it was built with.
 */
class SearchByMeaning(
    private val store: VectorSearchStore,
    /** Turns the query into a vector with the local model, at search priority. */
    private val embedText: suspend (String) -> FloatArray,
    /** The SHA-256 of the model file the app runs; the catalog pins it. */
    private val modelDigest: String = ModelCatalog.EMBEDDING.sha256,
    /** The remote models; their spaces are queried through it (ADR-0032). */
    private val remote: RemoteEmbedding? = null,
    /** The folders the user indexes, so coverage counts only them; null for every folder. */
    val folders: Flow<Set<String>?> = flowOf(null),
    /** The one place search shows, so a search's coverage counts only it; null for every place. */
    private val place: Flow<String?> = flowOf(null),
) {
    fun spaces(): Flow<List<EmbeddingSpace>> = store.spaces()

    /** Switches new searches to [spaceId]; only a READY space can be the default. */
    suspend fun setDefault(spaceId: String): Boolean = store.setDefault(spaceId)

    /** How far the index of [spaceId] is built, whatever place search shows. */
    suspend fun coverage(spaceId: String): Float = store.coverage(spaceId, folders.first())

    private suspend fun searchedCoverage(spaceId: String): Float = store.coverage(spaceId, folders.first(), place.first())

    /**
     * Marks spaces of another model file, or of a remote model that was removed, STALE and cancels their
     * jobs; run before indexing, so a job paused before the model changed cannot mix vectors of two models in one space.
     */
    suspend fun retireOldSpaces() {
        val old = store.spaces().first().filter { it.state !in RETIRED && !current(it) }
        store.markStale(old.map { it.spaceId })
    }

    /** Null when there is nothing to search: no space yet, or one whose model cannot query it now. */
    suspend operator fun invoke(query: String, spaceId: String? = null): MeaningResult? {
        if (query.isBlank()) return null
        val space = (if (spaceId != null) store.space(spaceId) else store.spaces().first().firstOrNull { it.isDefault }) ?: return null
        if (!searchable(space)) return null
        return search(space, query, mutableMapOf())
    }

    /** Loads the local model of the default space before the first query, so the search does not wait for it. */
    suspend fun warmUp() {
        val space = store.spaces().first().firstOrNull { it.isDefault } ?: return
        // A remote model has nothing to load here.
        if (!searchable(space) || remote?.spec(space.modelProfileId) != null) return
        try {
            embedText(space.queryPrefix ?: "")
        } catch (e: ModelNotInstalledException) {
            // the search says so when it runs
        } catch (e: ModelLoadException) {
            // the search says so when it runs
        }
    }

    /**
     * Photos and video scenes near [assetId] in the default space or [spaceId] (SRCH-001); the photo
     * itself is left out. Null when the space has no vector of it yet.
     */
    suspend fun similar(assetId: String, spaceId: String? = null): MeaningResult? {
        val space = (if (spaceId != null) store.space(spaceId) else store.spaces().first().firstOrNull { it.isDefault }) ?: return null
        if (!searchable(space)) return null
        val vector = store.vectorOf(space.spaceId, assetId) ?: return null
        val hits = store.nearest(space.spaceId, vector, LIMIT + 1).filter { it.assetId != assetId }
        return MeaningResult(space, hits, searchedCoverage(space.spaceId))
    }

    /**
     * Searches every space whose model can query it, each on its own (SRCH-005). The caller fuses
     * the rankings; similarities of different spaces are never compared. A remote model that fails or
     * is not allowed leaves its space out, and the others still answer.
     */
    suspend fun compare(query: String): List<MeaningResult> {
        if (query.isBlank()) return emptyList()
        val queries = mutableMapOf<Pair<String, String?>, FloatArray>()
        return searchableSpaces().mapNotNull { space ->
            try {
                search(space, query, queries)
            } catch (e: RemoteCallException) {
                null
            } catch (e: EgressDeniedException) {
                null
            }
        }
    }

    /** Spaces built with a model that runs now, and not retired. */
    suspend fun searchableSpaces(): List<EmbeddingSpace> = store.spaces().first().filter { searchable(it) }

    // Built with a model that runs now: a query vector of another model or file would land elsewhere (AC-004).
    private suspend fun searchable(space: EmbeddingSpace) = space.state in SEARCHABLE && current(space)

    private suspend fun current(space: EmbeddingSpace) =
        space.signature == ImageSpaces.signature(remote?.spec(space.modelProfileId) ?: space.specWith(modelDigest))

    /** [queries] keeps the query vector per model and prefix: spaces of one model share it. */
    private suspend fun search(space: EmbeddingSpace, query: String, queries: MutableMap<Pair<String, String?>, FloatArray>): MeaningResult = coroutineScope {
        // The coverage does not depend on the query: it is counted while the query is embedded and compared.
        val coverage = async { searchedCoverage(space.spaceId) }
        val vector = queries.getOrPut(space.modelProfileId to space.queryPrefix) {
            remote?.embedder(space.modelProfileId)?.query(query.trim()) ?: embedText((space.queryPrefix ?: "") + query.trim())
        }
        MeaningResult(space, store.nearest(space.spaceId, vector, LIMIT), coverage.await())
    }

    private companion object {
        val SEARCHABLE = setOf(SpaceState.BUILDING, SpaceState.VERIFYING, SpaceState.READY)
        val RETIRED = setOf(SpaceState.STALE, SpaceState.DELETING)
        const val LIMIT = 200
    }
}
