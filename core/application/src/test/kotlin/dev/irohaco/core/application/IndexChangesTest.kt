package dev.irohaco.core.application

import dev.irohaco.core.contracts.EmbeddingSpace
import dev.irohaco.core.contracts.EmbeddingSpaceSpec
import dev.irohaco.core.contracts.IndexItem
import dev.irohaco.core.contracts.IndexJobKind
import dev.irohaco.core.contracts.IndexJobProgress
import dev.irohaco.core.contracts.IndexJobState
import dev.irohaco.core.contracts.IndexJobStore
import dev.irohaco.core.contracts.IndexSettings
import dev.irohaco.core.contracts.MediaIndexStore
import dev.irohaco.core.contracts.VectorHit
import dev.irohaco.core.contracts.VectorSearchStore
import dev.irohaco.core.contracts.VideoQuality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Changes are indexed by themselves only when turned on, after the first index, and never over an open job (M2-12). */
class IndexChangesTest {
    private class Job(val kind: IndexJobKind, val byUser: Boolean, var state: IndexJobState, val items: List<IndexItem>)

    private val jobs = linkedMapOf<String, Job>()
    private var hasVectors = true
    private var changed = listOf(IndexItem("asset:new", "r"))
    private val auto = MutableStateFlow(true)
    private var allowed = true
    private val started = mutableListOf<String>()

    private val media = object : MediaIndexStore {
        override suspend fun ensureSpace(newSpaceId: String, spec: EmbeddingSpaceSpec, signature: String) = "s"
        override suspend fun findSpace(signature: String) = "s"
        override suspend fun hasVectors(spaceId: String) = hasVectors
        override suspend fun plan(spaceId: String, folders: Set<String>?, quality: VideoQuality, now: Long, withCloud: Boolean) = changed.also { planned += folders }
        override suspend fun source(targetId: String) = null

        override suspend fun assetOf(targetId: String) = null
        override fun lowCoverageVideos() = flowOf(0)
        override suspend fun memoItem(annotationId: String) = null
        override suspend fun pendingCount(spaceId: String, folders: Set<String>?, withCloud: Boolean) = changed.size
        override suspend fun putVector(spaceId: String, item: IndexItem, vectorId: String, vector: FloatArray, createdAt: Long) {}
    }

    private val jobStore = object : IndexJobStore {
        override suspend fun create(jobId: String, spaceId: String, kind: IndexJobKind, requestedByUser: Boolean, requestedAt: Long, items: List<IndexItem>) {
            jobs[jobId] = Job(kind, requestedByUser, IndexJobState.PLANNED, items)
        }
        override suspend fun state(jobId: String) = jobs[jobId]?.state
        override suspend fun transition(jobId: String, from: Set<IndexJobState>, to: IndexJobState): Boolean {
            val job = jobs.getValue(jobId)
            return (job.state in from).also { if (it) job.state = to }
        }
        override suspend fun nextPending(jobId: String) = null
        override suspend fun begin(jobId: String, item: IndexItem) {}
        override suspend fun commit(jobId: String, item: IndexItem, vectorId: String, vector: FloatArray, createdAt: Long) {}
        override suspend fun fail(jobId: String, item: IndexItem) {}
        override suspend fun skip(jobId: String, item: IndexItem) {}
        override suspend fun requeueRunning(jobId: String?, maxAttempts: Int) {}
        override suspend fun failUnstored(jobId: String) = 0
        override suspend fun retryFailed(jobId: String) {}
        override suspend fun pauseInterrupted() {}
        override suspend fun markSpaceReady(jobId: String) {}

        override suspend fun spaceOf(jobId: String) = "s"
        override fun progress(jobId: String): Flow<IndexJobProgress?> = flowOf(jobs[jobId]?.let { IndexJobProgress(it.state, it.items.size, 0, 0, 0) })
        override fun latest(): Flow<String?> = flowOf(jobs.keys.lastOrNull())
        override fun failedNames(jobId: String, limit: Int) = flowOf(emptyList<String>())
    }

    private val vectors = object : VectorSearchStore {
        override fun spaces() = flowOf(emptyList<EmbeddingSpace>())
        override suspend fun space(spaceId: String) = null
        override suspend fun setDefault(spaceId: String) = false
        override suspend fun markStale(spaceIds: List<String>) {}
        override suspend fun nearest(spaceId: String, query: FloatArray, limit: Int) = emptyList<VectorHit>()
        override suspend fun coverage(spaceId: String) = 1f
        override suspend fun vectorOf(spaceId: String, assetId: String): FloatArray? = null
    }

    private var ids = 0
    private val indexJobs = IndexJobs(jobStore, { _, _ -> floatArrayOf() }, { null }, { "job${ids++}" }, { 0 })
    private val plan = PlanMediaIndex(media, indexJobs, { "id" }, { 0 })
    private val planned = mutableListOf<Set<String>?>()
    private val settings = object : IndexSettings {
        override val autoIndex = auto
        override suspend fun setAutoIndex(enabled: Boolean) {
            auto.value = enabled
        }
        override val chargingOnly = MutableStateFlow(false)
        override suspend fun setChargingOnly(enabled: Boolean) {
            chargingOnly.value = enabled
        }
        override val indexFolders = MutableStateFlow<Set<String>?>(null)
        override suspend fun setIndexFolders(folders: Set<String>?) {
            indexFolders.value = folders
        }
    }
    private var charging = false
    private val indexChanges = IndexChanges(plan, indexJobs, SearchByMeaning(vectors, { floatArrayOf() }), settings, { charging }) { started += it; allowed }

    @Test
    fun `set to charging only, changes found on battery wait for a sync while charging`() = runTest {
        settings.setChargingOnly(true)
        indexChanges()
        assertEquals(emptyList(), started)
        indexChanges(changed = false) // still on battery
        assertEquals(emptyList(), started)
        charging = true
        indexChanges(changed = false)
        assertEquals(listOf("job0"), started)
    }

    @Test
    fun `a sync without changes starts nothing when nothing waits`() = runTest {
        indexChanges(changed = false)
        assertEquals(emptyList(), started)
    }

    @Test
    fun `changes are indexed by an incremental job the user did not start`() = runTest {
        indexChanges()
        assertEquals(listOf("job0"), started)
        val job = jobs.getValue("job0")
        assertEquals(IndexJobKind.INCREMENTAL to false, job.kind to job.byUser)
    }

    @Test
    fun `changes are looked for only in the folders the user indexes`() = runTest {
        settings.setIndexFolders(setOf("DCIM/Camera/"))
        indexChanges()
        assertEquals(setOf("DCIM/Camera/"), planned.last())
    }

    @Test
    fun `nothing starts when turned off, before the first index, or with nothing changed`() = runTest {
        auto.value = false
        indexChanges()
        auto.value = true
        hasVectors = false
        indexChanges()
        hasVectors = true
        changed = emptyList()
        indexChanges()
        assertEquals(emptyList(), started)
        assertEquals(emptyMap(), jobs.mapValues { it.value.state })
    }

    @Test
    fun `an open job is left alone`() = runTest {
        indexChanges()
        indexChanges()
        assertEquals(listOf("job0"), started)
    }

    @Test
    fun `a job the system does not let start waits paused`() = runTest {
        allowed = false
        indexChanges()
        assertEquals(IndexJobState.PAUSED, jobs.getValue("job0").state)
    }

    @Test
    fun `the count covers what is missing`() = runTest {
        assertEquals(1, plan.pendingCount())
    }

    @Test
    fun `with a remote model the user sees what goes out first, and nothing is indexed by itself`() = runTest {
        val remote = PlanMediaIndex(media, indexJobs, { "id" }, { 0 }) { ImageSpaces.LOCAL.copy(modelProfileId = "gem", modelDigest = "gemini-embedding") }
        changed = listOf(IndexItem("asset:a", "r"), IndexItem("asset:b", "r"), IndexItem("frame:f", "r"), IndexItem("memo:n", "rev:1"))
        assertEquals(PlanMediaIndex.Outgoing(photos = 2, frames = 1, memos = 1), remote.outgoing())
        assertNull(remote.changes())
        assertNull(plan.outgoing())
        assertEquals(emptyMap(), jobs.mapValues { it.value.state })
    }
}
