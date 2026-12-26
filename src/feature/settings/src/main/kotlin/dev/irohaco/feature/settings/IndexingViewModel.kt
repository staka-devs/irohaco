package dev.irohaco.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.BrowseLibrary
import dev.irohaco.core.application.IndexJobs
import dev.irohaco.core.application.PlanMediaIndex
import dev.irohaco.core.contracts.EmbeddingSpace
import dev.irohaco.core.contracts.IndexSettings
import dev.irohaco.core.contracts.LibraryFolder
import dev.irohaco.core.contracts.SpaceState
import dev.irohaco.core.contracts.VideoQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** Builds the index the search by meaning uses, and says where it stands (IDX-001, IDX-002). */
class IndexingViewModel(
    library: BrowseLibrary,
    private val indexJobs: IndexJobs,
    private val planMediaIndex: PlanMediaIndex,
    private val indexSettings: IndexSettings,
    spaces: Flow<List<EmbeddingSpace>>,
    /** Runs a job in the foreground service, so it carries on after the user leaves this screen. */
    private val runIndexJob: (String) -> Unit,
) : ViewModel() {
    /** The job requested last and where it stands (IDX-002, M2-04); null before the first one. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val indexing: StateFlow<IndexingUi?> = indexJobs.latest()
        .flatMapLatest { id ->
            if (id == null) {
                flowOf(null)
            } else {
                combine(indexJobs.progress(id).filterNotNull(), indexJobs.failedNames(id), indexJobs.pauseReason) { progress, failed, reason ->
                    IndexingUi(id, progress, failed, reason)
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Folders the user can index, the SD cards that are out left aside (IDX-001). */
    val indexFolders: StateFlow<List<LibraryFolder>> = library.folders()
        .map { folders -> folders.filterNot { it.offline } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Indexes changes by itself after a sync (IDX-005). */
    val autoIndex: StateFlow<Boolean> = indexSettings.autoIndex
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setAutoIndex(enabled: Boolean) {
        viewModelScope.launch { indexSettings.setAutoIndex(enabled) }
    }

    /** The automatic index waits for the charger. */
    val chargingOnly: StateFlow<Boolean> = indexSettings.chargingOnly
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setChargingOnly(enabled: Boolean) {
        viewModelScope.launch { indexSettings.setChargingOnly(enabled) }
    }

    /** Files and memos of the index's target that it lacks or has at an older revision; counted again whenever a job changes state. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val pendingCount: StateFlow<Int?> = combine(
        indexing.map { it?.progress?.state }.distinctUntilChanged(),
        indexSettings.indexFolders,
    ) { _, target -> target }
        .transformLatest {
            // The old number is not of the places chosen now.
            emit(null)
            emit(planMediaIndex.pendingCount(it))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The same count for each place ([LibraryFolder.place]), so the user sees which place the missing ones are on. */
    val pendingByPlace: StateFlow<Map<String, Int>> = combine(
        indexing.map { it?.progress?.state }.distinctUntilChanged(),
        indexFolders.map { folders -> folders.mapTo(mutableSetOf()) { it.place } }.distinctUntilChanged(),
    ) { _, places -> places.associateWith { planMediaIndex.pendingCount(setOf(it)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Images no index takes (empty files, vector images), so the user knows why they are not found. */
    val unreadableCount: StateFlow<Int> = indexing.map { it?.progress?.state }.distinctUntilChanged()
        .map { planMediaIndex.unreadableCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** The model file changed: the old index is STALE and none of the new one exists yet (ADR-0003). */
    val needsRebuild: StateFlow<Boolean> = spaces
        .map { list -> list.any { it.state == SpaceState.STALE } && list.none { it.state in LIVE } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Videos whose frames stop before their end (PRD §5.2). */
    val lowCoverageVideos: StateFlow<Int> = planMediaIndex.lowCoverageVideos()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private var planning: Job? = null
    private val _preparing = MutableStateFlow(false)
    private val _startFailed = MutableStateFlow(false)

    /** True while the files to index are listed, before the job exists. */
    val preparing: StateFlow<Boolean> = _preparing

    /** The last start could not list the files or start the job; the user can try again. */
    val startFailed: StateFlow<Boolean> = _startFailed

    /** An index waiting for the user to agree to what it sends to a remote model (ARCHITECTURE §9.2). */
    data class PendingSend(val folders: Set<String>?, val quality: VideoQuality, val outgoing: PlanMediaIndex.Outgoing)

    private val _pendingSend = MutableStateFlow<PendingSend?>(null)

    /** Shown as a confirmation; nothing leaves the device until the user agrees. Not kept anywhere. */
    val pendingSend: StateFlow<PendingSend?> = _pendingSend

    /** What the index covers, as [IndexSettings.indexFolders]. */
    val indexTarget: StateFlow<Set<String>?> = indexSettings.indexFolders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Kept at once, for the next index, the index of changes and search's coverage. */
    fun setIndexTarget(target: Set<String>?) {
        viewModelScope.launch { indexSettings.setIndexFolders(target) }
    }

    /**
     * Plans an index of [folders] (as [indexTarget]), videos at [quality], and runs
     * it. With a remote model it first counts what would be sent and waits for [confirmSend].
     */
    fun startIndex(folders: Set<String>?, quality: VideoQuality) = plan {
        val outgoing = planMediaIndex.outgoing(folders, quality)
        if (outgoing != null) {
            _pendingSend.value = PendingSend(folders, quality, outgoing)
        } else {
            runIndexJob(planMediaIndex(folders, quality))
        }
    }

    /** The user agreed to send what [pendingSend] showed. */
    fun confirmSend() {
        val pending = _pendingSend.value ?: return
        _pendingSend.value = null
        plan { runIndexJob(planMediaIndex(pending.folders, pending.quality)) }
    }

    fun dismissSend() {
        _pendingSend.value = null
    }

    private fun plan(block: suspend () -> Unit) {
        if (planning?.isActive == true) return
        _startFailed.value = false
        planning = viewModelScope.launch {
            _preparing.value = true
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _startFailed.value = true // also when the system refuses the foreground service
            } finally {
                _preparing.value = false
            }
        }
    }

    /** Stops listing the files; nothing is kept, as no job was made yet. */
    fun cancelPreparing() {
        planning?.cancel()
    }

    fun dismissStartFailed() {
        _startFailed.value = false
    }

    fun pauseIndex(jobId: String) {
        viewModelScope.launch { indexJobs.pause(jobId) }
    }

    fun resumeIndex(jobId: String) = runIndexJob(jobId)

    fun cancelIndex(jobId: String) {
        viewModelScope.launch { indexJobs.cancel(jobId) }
    }

    fun retryIndex(jobId: String) {
        viewModelScope.launch {
            indexJobs.retryFailed(jobId)
            runIndexJob(jobId)
        }
    }
}

private val LIVE = setOf(SpaceState.BUILDING, SpaceState.VERIFYING, SpaceState.READY)
