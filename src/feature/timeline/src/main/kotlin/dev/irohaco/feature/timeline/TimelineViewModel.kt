package dev.irohaco.feature.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dev.irohaco.core.application.GetLibraryAccess
import dev.irohaco.core.application.GetTimelinePage
import dev.irohaco.core.application.MarkMedia
import dev.irohaco.core.application.ManageCollections
import dev.irohaco.core.application.ShownSources
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.Album
import dev.irohaco.core.contracts.DateGrouping
import dev.irohaco.core.contracts.TimelineSettings
import java.time.Instant
import java.time.LocalDate
import dev.irohaco.core.contracts.Tag
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import dev.irohaco.core.application.OrganizeMedia
import dev.irohaco.core.application.PrepareShare
import dev.irohaco.core.contracts.FileOperationResult
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.ShareCandidate
import dev.irohaco.core.contracts.ShareLocationPolicy
import dev.irohaco.core.contracts.SharingSettings
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.domain.MediaLibraryAccess
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.time.ZoneId

class TimelineViewModel(
    private val getPage: GetTimelinePage,
    private val getAccess: GetLibraryAccess,
    private val organize: OrganizeMedia,
    /** Syncs the catalog after this screen changed files, so the grid shows the result. */
    private val onLibraryChanged: suspend () -> Unit,
    /** Folders hidden from the timeline (GAL-002); the viewer opened from here hides them too. */
    excludedFolders: Flow<Set<FolderRef>> = emptyFlow(),
    private val mark: MarkMedia? = null,
    private val collections: ManageCollections? = null,
    private val settings: TimelineSettings? = null,
    private val share: PrepareShare? = null,
    private val sharingSettings: SharingSettings? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** The places photos were taken at, with their numbers of files, for the place filter. */
    val placeCounts: suspend (includeInferred: Boolean) -> Map<String, Int> = { emptyMap() },
    /** This device and the connected accounts, which the side sheet shows or hides (ADR-0035). */
    private val sources: ShownSources? = null,
    /** Moves cloud photos to their services' trash and lists the accounts again (ADR-0035). */
    private val trashCloud: suspend (List<String>) -> Unit = {},
) : ViewModel() {
    /** The connected accounts, listed in the side sheet under this device. */
    val accounts: StateFlow<List<CloudAccount>> = (sources?.accounts ?: flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setPlace(place: String) {
        viewModelScope.launch { sources?.setPlace(place) }
    }

    private var source: TimelineCellPagingSource? = null

    private val _layout = MutableStateFlow<CellLayout?>(null)

    /** Where the headers of the shown order fall, so the grid knows a placeholder's row before its page loads. */
    internal val layout: StateFlow<CellLayout?> = _layout.asStateFlow()

    private val _grouping = MutableStateFlow(DateGrouping.DAY)

    /** The unit of the date headers, from the settings (GAL-012). */
    val dateGrouping: StateFlow<DateGrouping> = _grouping.asStateFlow()

    fun setDateGrouping(grouping: DateGrouping) {
        viewModelScope.launch { settings?.setDateGrouping(grouping) }
    }

    /** Whether to tell the user once that pinching changes the number of columns. */
    val showPinchHint: StateFlow<Boolean> = (settings?.pinchHintShown?.map { !it } ?: flowOf(false))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** The columns the user last chose, kept across launches; null until they first change them. */
    val columns: StateFlow<Int?> = (settings?.timelineColumns ?: flowOf(null))
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setColumns(columns: Int) {
        viewModelScope.launch { settings?.setTimelineColumns(columns) }
    }

    /** Whether the grid pins photos and videos that have a place, from the settings. */
    val locationPin: StateFlow<Boolean> = (settings?.locationPin ?: flowOf(true))
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun pinchHintShown() {
        viewModelScope.launch { settings?.setPinchHintShown() }
    }

    // The layout of the current order, kept across the new sources a jump makes, so a jump does not sort the library again.
    private var kept: CellLayout? = null

    /** Reads the order again: it, the filter or the library changed. */
    private fun reload() {
        kept = null
        source?.invalidate()
    }

    val cells: Flow<PagingData<TimelineCell>> =
        Pager(PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true, jumpThreshold = PAGE_SIZE * 4)) {
            val asked = getPage.query.value
            TimelineCellPagingSource(
                getPage, zone, _grouping.value,
                { kept = it; _layout.value = it; if (asked == getPage.query.value) _reordering.value = false },
                asked, layout = kept,
            ).also { source = it }
        }.flow
            .cachedIn(viewModelScope)

    /** The order and filter, shared with the viewer (GAL-006). */
    val query: StateFlow<TimelineQuery> = getPage.query.asStateFlow()

    private val _reordering = MutableStateFlow(false)

    /** From a new order or filter until it is read: a large library takes a while, with the old order still on screen. */
    val reordering: StateFlow<Boolean> = _reordering.asStateFlow()

    private val _scrollToTop = Channel<Unit>(Channel.CONFLATED)

    /** A new order makes the old position meaningless, so the grid starts again from the top. */
    val scrollToTop: Flow<Unit> = _scrollToTop.receiveAsFlow()

    fun setQuery(query: TimelineQuery) {
        if (query == getPage.query.value) return
        _reordering.value = true
        getPage.query.value = query
        reload()
        _scrollToTop.trySend(Unit)
        clearSelection() // selected items may no longer be shown
    }

    private val _access = MutableStateFlow(getAccess())
    val access: StateFlow<MediaLibraryAccess> = _access.asStateFlow()

    init {
        viewModelScope.launch { getPage.changes().collect { reload() } }
        viewModelScope.launch {
            settings?.dateGrouping?.collect {
                _grouping.value = it
                reload()
            }
        }
        viewModelScope.launch {
            excludedFolders.collect { excluded ->
                getPage.query.update { it.copy(excludedFolders = excluded) }
                reload()
            }
        }
    }

    /** Selected items in the order they were picked; empty means the grid is not in selection mode. */
    private val _selection = MutableStateFlow<Map<String, TimelineItem>>(emptyMap())
    val selection: StateFlow<Map<String, TimelineItem>> = _selection.asStateFlow()

    private val _selectedGroups = MutableStateFlow<Set<LocalDate>>(emptySet())

    /** Groups (by their first day) whose header selected all of them; their header shows as selected. */
    val selectedGroups: StateFlow<Set<LocalDate>> = _selectedGroups.asStateFlow()

    fun toggle(item: TimelineItem) {
        _selection.value = _selection.value.toggled(item)
        val day = Instant.ofEpochMilli(item.sortTimeMs).atZone(zone).toLocalDate()
        _selectedGroups.value -= day.groupStart(_grouping.value)
    }

    fun setSelection(selection: Map<String, TimelineItem>) {
        _selection.value = selection
    }

    fun clearSelection() {
        _selection.value = emptyMap()
        _selectedGroups.value = emptySet()
    }

    // After the selection exists, as a new choice of places clears it.
    init {
        viewModelScope.launch {
            sources?.hidden?.collect { hidden ->
                if (hidden == getPage.query.value.hiddenSources) return@collect
                getPage.query.update { it.copy(hiddenSources = hidden) }
                reload()
                _scrollToTop.trySend(Unit)
                clearSelection()
            }
        }
    }

    /** Selects every item of the group starting on [start], loaded or not; again, unselects them. */
    fun toggleGroup(start: LocalDate) {
        viewModelScope.launch {
            val grouping = _grouping.value
            val group = getPage.between(
                start.atStartOfDay(zone).toInstant().toEpochMilli(),
                groupEnd(start, grouping).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
            val all = start in _selectedGroups.value
            _selection.value = if (all) _selection.value - group.map { it.assetId }.toSet() else _selection.value.toggledGroup(group)
            _selectedGroups.value = if (all) _selectedGroups.value - start else _selectedGroups.value + start
        }
    }

    /** What the fast scrollbar's bubble names at this position (PRD GAL-014). */
    suspend fun labelAt(index: Int) = getPage.labelAt(_layout.value?.mediaBefore(index) ?: index)

    /** Shares with the user's GPS policy (PRD MET-003). */
    val sharing = ShareSupport(share, sharingSettings)

    enum class Operation { MOVE, COPY, RENAME }

    /** What a finished move, copy or rename reports in the Snackbar. */
    /** [cloud] when the files are in an account, whose failures come from the connection rather than the storage. */
    data class Outcome(val operation: Operation, val result: FileOperationResult, val count: Int, val cloud: Boolean = false)

    private val _outcomes = Channel<Outcome>(Channel.BUFFERED)
    val outcomes: Flow<Outcome> = _outcomes.receiveAsFlow()

    private val _folders = MutableStateFlow<List<String>>(emptyList())
    val folders: StateFlow<List<String>> = _folders.asStateFlow()

    /** The folders [items] can go to: an account's own for cloud files. */
    fun loadFolders(items: List<TimelineItem>) {
        _folders.value = emptyList()
        viewModelScope.launch { _folders.value = organize.folders(items) }
    }

    suspend fun currentName(item: TimelineItem): String? = organize.currentName(item)

    fun move(items: List<TimelineItem>, folder: String) = run(Operation.MOVE, items) { organize.move(items, folder) }

    fun copy(items: List<TimelineItem>, folder: String) = run(Operation.COPY, items) { organize.copy(items, folder) }

    fun rename(item: TimelineItem, base: String) = run(Operation.RENAME, listOf(item)) { organize.rename(item, base) }

    // A failure keeps the selection, so the user can try again or pick another folder.
    private fun run(operation: Operation, items: List<TimelineItem>, action: suspend () -> FileOperationResult) {
        viewModelScope.launch {
            val result = action()
            onLibraryChanged()
            if (result == FileOperationResult.DONE) clearSelection()
            _outcomes.send(Outcome(operation, result, items.size, items.any { it.inCloud() }))
        }
    }

    private val _cloudTrashed = Channel<CloudTrashed>(Channel.BUFFERED)
    val cloudTrashed: Flow<CloudTrashed> = _cloudTrashed.receiveAsFlow()

    /** [keepSelection] while the device's photos of the selection still wait for the system's dialog. */
    fun trashCloud(items: List<TimelineItem>, keepSelection: Boolean) {
        viewModelScope.launch {
            val result = trashInCloud(trashCloud, items)
            if (result.done && !keepSelection) clearSelection()
            _cloudTrashed.send(result)
        }
    }

    /** Adds the selection to the favorites, or removes it when every item already is one. */
    fun setFavorite(items: List<TimelineItem>, favorite: Boolean) {
        viewModelScope.launch {
            mark?.setFavorite(items, favorite)
            clearSelection()
        }
    }

    val tags: StateFlow<List<Tag>> =
        (collections?.tags() ?: flowOf(emptyList())).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val albums: StateFlow<List<Album>> =
        (collections?.albums() ?: flowOf(emptyList())).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addTag(items: List<TimelineItem>, name: String) {
        viewModelScope.launch {
            collections?.addTag(items, name)
            clearSelection()
        }
    }

    fun addToAlbum(items: List<TimelineItem>, albumId: String?, newTitle: String? = null) {
        viewModelScope.launch {
            val collections = collections ?: return@launch
            val id = albumId ?: collections.createAlbum(newTitle ?: return@launch)
            collections.addToAlbum(id, items)
            clearSelection()
        }
    }

    /** Called when the screen resumes, since the user may have changed the grant in system settings. */
    fun refreshAccess() {
        _access.value = getAccess()
    }

    private companion object {
        // Pages of a few hundred, so a fling over a 28-column grid stays within loaded pages instead of jumping:
        // each jump reloads the grid around the new position, which shifts it and composes every cell again.
        const val PAGE_SIZE = 500
    }
}
