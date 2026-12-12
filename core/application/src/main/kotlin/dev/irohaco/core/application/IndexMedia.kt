package dev.irohaco.core.application

import dev.irohaco.core.contracts.EmbeddingSpaceSpec
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.IndexItem
import dev.irohaco.core.contracts.IndexItemProcessor
import dev.irohaco.core.contracts.IndexItemSkipped
import dev.irohaco.core.contracts.IndexJobKind
import dev.irohaco.core.contracts.IndexJobState
import dev.irohaco.core.contracts.IndexSettings
import dev.irohaco.core.contracts.IndexSource
import dev.irohaco.core.contracts.MediaIndexStore
import dev.irohaco.core.contracts.TextIndexStore
import dev.irohaco.core.contracts.TextMatch
import dev.irohaco.core.contracts.TextRecognizer
import dev.irohaco.core.contracts.VideoQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.security.MessageDigest

/** The space photos go into with the local model (ARCHITECTURE §4.1); queries carry the model card's prefix. */
object ImageSpaces {
    val LOCAL = EmbeddingSpaceSpec(
        modelProfileId = ModelCatalog.EMBEDDING.id,
        modelDigest = ModelCatalog.EMBEDDING.sha256,
        dimension = 768,
        normalization = "L2",
        queryPrefix = "task: search result | query: ",
        corpusPrefix = null,
        preprocessingSignature = "image:mediastore-thumbnail-768:jpeg-90",
    )

    /** Any change to the model file, size, prefixes or preprocessing gives another space (ADR-0003). */
    fun signature(spec: EmbeddingSpaceSpec): String {
        val text = with(spec) { listOf(modelProfileId, modelDigest, dimension, normalization, queryPrefix, corpusPrefix, preprocessingSignature).joinToString("\u0000") }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Plans an index the user asked for (IDX-001, IDX-003, IDX-004): every available image, and frames of
 * every available video at [VideoQuality], in the chosen folders, that have no vector of their current
 * revision yet. The first job of a space is INITIAL. The space is the one of the model the user picked.
 */
class PlanMediaIndex(
    private val store: MediaIndexStore,
    private val jobs: IndexJobs,
    private val newId: () -> String,
    private val now: () -> Long,
    private val spec: suspend () -> EmbeddingSpaceSpec = { ImageSpaces.LOCAL },
) {
    /** How many photos, video frames and memos an index would send to a remote model. */
    data class Outgoing(val photos: Int, val frames: Int, val memos: Int) {
        // shortcut: a fixed size per picture (768 px JPEG, sent as base64), not each file's; measure them if the guess misleads.
        /** A rough amount of data, for the user to weigh before agreeing (PRD §10). */
        val estimatedBytes: Long get() = (photos + frames) * BYTES_PER_PICTURE

        companion object {
            const val BYTES_PER_PICTURE = 200_000L
        }
    }

    /** Returns the planned job's id; folders are relative paths, null meaning every folder. */
    suspend operator fun invoke(folders: Set<String>? = null, quality: VideoQuality = VideoQuality.BALANCED): String {
        val spec = spec()
        val signature = ImageSpaces.signature(spec)
        val spaceId = store.ensureSpace(newId(), spec, signature)
        val kind = if (store.hasVectors(spaceId)) IndexJobKind.INCREMENTAL else IndexJobKind.INITIAL
        return jobs.start(spaceId, kind, store.plan(spaceId, folders, quality, now(), withCloud = spec.isLocal()), requestedByUser = true)
    }

    /**
     * Plans an index of what changed since the last one (IDX-005): new and edited files and memos of
     * every folder. It never makes the first index, which only the user starts, and plans nothing when
     * nothing changed; null then. With a remote model it plans nothing: files leave the device only
     * after the user has seen how many (ARCHITECTURE §9.2).
     */
    /** Indexes what changed in [folders] (relative paths; null for every folder) since the last index. */
    suspend fun changes(folders: Set<String>? = null): String? {
        val spec = spec()
        if (spec.modelProfileId != ImageSpaces.LOCAL.modelProfileId) return null
        val spaceId = store.findSpace(ImageSpaces.signature(spec))?.takeIf { store.hasVectors(it) } ?: return null
        val items = store.plan(spaceId, folders, VideoQuality.BALANCED, now()).ifEmpty { return null }
        return jobs.start(spaceId, IndexJobKind.INCREMENTAL, items, requestedByUser = false)
    }

    /** How many files and memos in [folders] (null for everything) the current index lacks or has at an older revision; all of them before the first index. */
    suspend fun pendingCount(folders: Set<String>? = null): Int {
        val spec = spec()
        return store.pendingCount(store.findSpace(ImageSpaces.signature(spec)).orEmpty(), folders, withCloud = spec.isLocal())
    }

    /** Images left out of every index because no thumbnail can be made of them. */
    suspend fun unreadableCount(): Int = store.unreadableCount()

    /**
     * What an index of [folders] would send when the picked model is remote, for the user to agree to
     * first (ARCHITECTURE §9.2); null for the local model, which sends nothing.
     */
    suspend fun outgoing(folders: Set<String>? = null, quality: VideoQuality = VideoQuality.BALANCED): Outgoing? {
        val spec = spec()
        if (spec.modelProfileId == ImageSpaces.LOCAL.modelProfileId) return null
        val items = store.plan(store.findSpace(ImageSpaces.signature(spec)).orEmpty(), folders, quality, now(), withCloud = false)
        val frames = items.count { it.targetId.startsWith("frame:") }
        val memos = items.count { it.targetId.startsWith("memo:") }
        return Outgoing(items.size - frames - memos, frames, memos)
    }

    /** Videos not covered to their end, for the low coverage notice. */
    fun lowCoverageVideos(): Flow<Int> = store.lowCoverageVideos()
}

/**
 * Indexes changes by itself after the catalog syncs, when the user turned it on (IDX-005). It first
 * retires spaces of an older model file, and leaves a job that is already open alone. Set to charging
 * only, it waits for a sync while the device charges.
 */
class IndexChanges(
    private val plan: PlanMediaIndex,
    private val jobs: IndexJobs,
    private val meaning: SearchByMeaning,
    private val settings: IndexSettings,
    /** Whether the device is charging now. */
    private val charging: () -> Boolean,
    /** Runs the job in the foreground service; returns false when the system does not allow it now. */
    private val run: (String) -> Boolean,
) {
    // shortcut: kept in memory only; changes left when the process dies are indexed at the next change.
    @Volatile private var waitingForCharger = false

    /** [changed]: the sync found changes; without them it runs only for changes left for the charger. */
    suspend operator fun invoke(changed: Boolean = true) {
        if (!changed && !waitingForCharger) return
        meaning.retireOldSpaces()
        if (!settings.autoIndex.first()) return
        waitingForCharger = settings.chargingOnly.first() && !charging()
        if (waitingForCharger) return
        jobs.recover()
        val latest = jobs.latest().first()?.let { jobs.progress(it).first() }
        if (latest != null && latest.state in OPEN) return
        val jobId = plan.changes(settings.indexFolders.first()) ?: return
        // Not allowed to start from where the app is now: the job waits paused for the user to resume it.
        if (!run(jobId)) jobs.pause(jobId)
    }

    private companion object {
        val OPEN = setOf(IndexJobState.PLANNED, IndexJobState.RUNNING, IndexJobState.PAUSING, IndexJobState.PAUSED, IndexJobState.VERIFYING)
    }
}

/**
 * Embeds one image or video frame and reads its text (INDEX_STATE_MACHINE.md §4 steps 3–4, IDX-003).
 * A file that is gone or changed is skipped, both before and after the model runs, so a vector or text
 * never lands on a newer revision. Text that cannot be read leaves the vector in place. A space of a
 * remote model is filled by that model, and text is read on this device either way.
 */
/** Cloud photos are indexed only by the local model; a remote one never gets them (ADR-0035). */
private fun EmbeddingSpaceSpec.isLocal() = modelProfileId == ImageSpaces.LOCAL.modelProfileId

class EmbedMediaItem(
    private val store: MediaIndexStore,
    private val reader: IndexImageReader,
    private val recognizer: TextRecognizer?,
    private val texts: TextIndexStore?,
    /** Turns a search memo into a vector of the same space (the local model has no corpus prefix). */
    private val embedText: suspend (String) -> FloatArray,
    /** Runs the model at background priority; searches by the user go first. */
    private val embed: suspend (ByteArray) -> FloatArray,
    /** The model of each space: the remote model it was built with, or null for the local one. */
    private val remote: suspend (spaceId: String) -> RemoteEmbedding.Embedder? = { null },
) : IndexItemProcessor {
    override suspend fun embed(item: IndexItem, spaceId: String): FloatArray {
        val model = remote(spaceId)
        val source = current(item)
        val assetId = if (model != null) store.assetOf(item.targetId) else null
        val bytes = when (source) {
            is IndexSource.Image -> reader.read(source.contentUri)
            is IndexSource.Frame -> reader.readFrame(source.contentUri, source.timestampMs)
            is IndexSource.Text -> return (model?.memo(source.text, assetId) ?: embedText(source.text)).also { current(item) }
        }
        val vector = when {
            model == null -> embed(bytes)
            source is IndexSource.Frame -> model.frame(bytes, assetId)
            else -> model.image(bytes, assetId)
        }
        val text = recognizer?.let { recognize(it, bytes) }
        current(item)
        if (text != null) texts?.recordOcr(item.targetId, item.sourceRevisionDigest, text, recognizer.engineRevision)
        return vector
    }

    private suspend fun recognize(recognizer: TextRecognizer, bytes: ByteArray): String? = try {
        recognizer.recognize(bytes)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null // the vector still counts; the text is read again when the file is indexed next
    }

    private suspend fun current(item: IndexItem) = store.source(item.targetId)
        ?.takeIf { it.revisionDigest == item.sourceRevisionDigest }
        ?: throw IndexItemSkipped("${item.targetId} is gone or has changed")
}

/** Finds files by the text in them (IDX-003); the search screen (M2-09) shows the matches. */
class SearchText(private val store: TextIndexStore) {
    suspend operator fun invoke(query: String): List<TextMatch> = if (query.isBlank()) emptyList() else store.search(query.trim(), LIMIT)

    private companion object {
        const val LIMIT = 200
    }
}
