package dev.irohaco.feature.timeline.viewer

import dev.irohaco.core.contracts.NamedPlace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dev.irohaco.core.application.AnswerChoices
import dev.irohaco.core.application.AskLibrary
import dev.irohaco.core.application.AskResult
import dev.irohaco.core.application.GetMediaDetails
import dev.irohaco.core.application.BrowseMap
import dev.irohaco.core.application.GetTimelinePage
import dev.irohaco.core.application.LocationHistory
import dev.irohaco.core.application.PrepareShare
import dev.irohaco.core.contracts.SharingSettings
import dev.irohaco.feature.timeline.ShareSupport
import dev.irohaco.core.contracts.HistoryReview
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.Annotation
import dev.irohaco.core.contracts.AnnotationKind
import dev.irohaco.core.contracts.AnnotationRevision
import dev.irohaco.core.contracts.AssetMarks
import dev.irohaco.core.application.MarkMedia
import dev.irohaco.core.application.EditMetadata
import dev.irohaco.core.application.FileWriteResult
import dev.irohaco.core.application.WriteMetadataToFile
import dev.irohaco.core.contracts.FieldEdit
import dev.irohaco.core.contracts.MetadataEdits
import dev.irohaco.core.contracts.MetadataField
import dev.irohaco.core.application.ManageAnnotations
import dev.irohaco.core.application.ManageCollections
import dev.irohaco.core.contracts.Tag
import dev.irohaco.core.contracts.MediaFormatProbe
import dev.irohaco.core.domain.MediaFormat
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import dev.irohaco.core.domain.Detail
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.domain.MediaDetails
import dev.irohaco.core.domain.MediaDetailsResult
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.feature.timeline.TimelinePagingSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import dev.irohaco.feature.timeline.CloudTrashed
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.TextIndexStore
import dev.irohaco.feature.timeline.trashInCloud
import kotlin.math.max

/**
 * Opens the timeline at one asset and pages through its neighbours in timeline order. It owns the
 * video player, so playback survives rotation and is released when the viewer closes.
 *
 * @param startPositionMs plays the opened video from this position right away (`PlayVideoAt`).
 * @param newPlayer creates the Media3 player on first playback; the app supplies an ExoPlayer.
 */
class ViewerViewModel(
    private val getPage: GetTimelinePage,
    assetId: String,
    startPositionMs: Long? = null,
    private val newPlayer: () -> Player,
    private val getDetails: GetMediaDetails? = null,
    /** The list the viewer was opened from: the timeline's choice, or one folder of the library. */
    private val query: TimelineQuery = getPage.query.value,
    private val mark: MarkMedia? = null,
    private val collections: ManageCollections? = null,
    private val formatProbe: MediaFormatProbe? = null,
    private val map: BrowseMap? = null,
    private val annotations: ManageAnnotations? = null,
    private val metadata: EditMetadata? = null,
    private val writer: WriteMetadataToFile? = null,
    /** Answers questions about the page on screen with a local model (#201); null hides "Ask AI". */
    private val ask: AskLibrary? = null,
    /** Places from the location history for files without GPS (#213); null shows none. */
    private val history: LocationHistory? = null,
    share: PrepareShare? = null,
    sharingSettings: SharingSettings? = null,
    /** Moves cloud photos to their services' trash and lists the accounts again (ADR-0035). */
    private val trashCloud: suspend (List<String>) -> Unit = {},
    /** The connected accounts, to name the service whose trash a cloud photo goes to. */
    accounts: Flow<List<CloudAccount>> = flowOf(emptyList()),
    /** The text read in photos and videos, and the user's corrections of it. */
    private val texts: TextIndexStore? = null,
) : ViewModel() {
    val accounts: StateFlow<List<CloudAccount>> = accounts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Whether the online map may show, so the location editor can offer the map and the place search (ADR-0011). */
    val mapAllowed: StateFlow<Boolean> = (map?.allowed ?: flowOf(false)).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    suspend fun findPlaces(query: String): List<NamedPlace> = map?.findPlaces(query).orEmpty()

    /** Shares with the user's GPS policy, as the timeline does (PRD MET-003). */
    val sharing = ShareSupport(share, sharingSettings)

    private val currentItem = MutableStateFlow<TimelineItem?>(null)
    private val current = currentItem.map { it?.assetId }.distinctUntilChanged()

    // Counts the writes to files, so what was read from the page's file is read again.
    private val fileWrites = MutableStateFlow(0)

    /** RAW, HDR or Motion Photo of the page on screen, for its label (PRD GAL-009). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val format: StateFlow<MediaFormat> = currentItem
        .flatMapLatest { item -> flow { emit(if (item == null || formatProbe == null) MediaFormat() else formatProbe.probe(item.contentUri, item.kind)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MediaFormat())

    /** The user's edits of the page on screen, kept in the DB (PRD MET-002). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val edits: StateFlow<MetadataEdits> = current
        .flatMapLatest { id -> if (id == null || metadata == null) flowOf(MetadataEdits()) else metadata.edits(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MetadataEdits())

    /** GPS of the page on screen, read the same way as the details sheet (PRD GAL-013), unless the user edited it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val location: StateFlow<Detail<GeoPoint>> = currentItem.combine(fileWrites) { item, _ -> item }
        .flatMapLatest { item ->
            flow {
                emit(
                    if (item == null || getDetails == null) {
                        Detail.Missing
                    } else {
                        when (val result = getDetails(item)) {
                            is MediaDetailsResult.Read -> {
                                fileRead = item.assetId to result.details
                                metadata?.compareWithFile(item.assetId, result.details)
                                result.details.location
                            }
                            MediaDetailsResult.FileUnavailable -> Detail.Missing
                        }
                    },
                )
            }
        }
        .combine(edits) { file, edits ->
            when (val edit = edits.location) {
                null -> file
                FieldEdit.Removed -> Detail.Missing
                is FieldEdit.Set -> Detail.Value(edit.value)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Detail.Missing)

    /** The place name of the page on screen, once the user allowed lookups (GAL-017, ADR-0011). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val placeName: StateFlow<String?> = combine(currentItem, location) { item, location -> item to location }
        .flatMapLatest { (item, location) ->
            flow { emit(if (item == null || map == null || location !is Detail.Value) null else map.placeName(item.assetId, location.value)) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The undecided place from the location history of the page on screen (#213). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val historyPlace: StateFlow<HistoryReview?> = current
        .flatMapLatest { id -> if (id == null || history == null) flowOf(null) else history.candidate(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun decideHistoryPlace(review: HistoryReview, confirmed: Boolean) {
        viewModelScope.launch { history?.decide(listOf(review), confirmed) }
    }

    /** Favorite and rating of the page on screen (PRD GAL-007). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val marks: StateFlow<AssetMarks> = current
        .flatMapLatest { id -> if (id == null || mark == null) flowOf(AssetMarks()) else mark.marks(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AssetMarks())

    @OptIn(ExperimentalCoroutinesApi::class)
    val tags: StateFlow<List<Tag>> = current
        .flatMapLatest { id -> if (id == null || collections == null) flowOf(emptyList()) else collections.tagsOf(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allTags: StateFlow<List<Tag>> =
        (collections?.tags() ?: flowOf(emptyList())).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addTag(item: TimelineItem, name: String) {
        viewModelScope.launch { collections?.addTag(listOf(item), name) }
    }

    fun removeTag(item: TimelineItem, tagId: String) {
        viewModelScope.launch { collections?.removeTag(item.assetId, tagId) }
    }

    /** Search memos of the page on screen (ANN-001). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val memos: StateFlow<List<Annotation>> = current
        .flatMapLatest { id -> if (id == null || annotations == null) flowOf(emptyList()) else annotations.annotations(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The text in a page, null when there is none, and whether the user [corrected] it. */
    data class ShownText(val text: String? = null, val corrected: Boolean = false)

    private val textEdits = MutableStateFlow(0)

    /** Text read in the page on screen, as the user corrected it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val shownText: StateFlow<ShownText> = combine(current, textEdits) { id, _ -> id }
        .mapLatest { id -> if (id == null || texts == null) ShownText() else ShownText(texts.textIn(id), texts.isCorrected(id)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShownText())

    /** null goes back to what was read. */
    fun correctText(item: TimelineItem, text: String?) {
        viewModelScope.launch {
            texts?.correct(item.assetId, text)
            textEdits.value++
        }
    }

    private val _sceneNotIndexed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** A memo for the playing scene could not be added: that scene is not indexed yet (#155). */
    val sceneNotIndexed: SharedFlow<Unit> = _sceneNotIndexed.asSharedFlow()

    /** [atScene]: on the scene of the video playing now, rather than on the whole file. */
    fun addMemo(item: TimelineItem, kind: AnnotationKind, text: String, atScene: Boolean = false) {
        // The player is read on the main thread, where it lives.
        val at = playing.value?.takeIf { it.first == item.assetId }?.second?.currentPosition ?: 0
        viewModelScope.launch {
            if (!atScene) {
                annotations?.add(item.assetId, kind, text)
            } else if (annotations?.addToScene(item.assetId, at, kind, text) == false) {
                _sceneNotIndexed.tryEmit(Unit)
            }
        }
    }

    fun editMemo(annotationId: String, text: String) {
        viewModelScope.launch { annotations?.edit(annotationId, text) }
    }

    fun setMemoSearchable(annotationId: String, searchable: Boolean) {
        viewModelScope.launch { annotations?.setSearchable(annotationId, searchable) }
    }

    fun deleteMemo(annotationId: String) {
        viewModelScope.launch { annotations?.delete(annotationId) }
    }

    suspend fun memoHistory(annotationId: String): List<AnnotationRevision> = annotations?.history(annotationId).orEmpty()

    fun showing(item: TimelineItem?) {
        if (item?.assetId != currentItem.value?.assetId) closeAsk()
        currentItem.value = item
    }

    val canAsk = ask != null

    private val _turns = MutableStateFlow<List<AskTurn>>(emptyList())
    val turns: StateFlow<List<AskTurn>> = _turns.asStateFlow()

    /** The models that can answer, switched from the question sheet. */
    val answerModels: StateFlow<AnswerChoices?> =
        (ask?.choices ?: flowOf(null)).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The thinking depth the next questions ask for; null for the model's own. */
    fun chooseAnswerEffort(value: String?) {
        ask?.chooseEffort(value)
    }

    fun chooseAnswerModel(id: String) {
        val library = ask ?: return
        viewModelScope.launch {
            library.choose(id)
            library.warmUp()
        }
    }
    private var asking: Job? = null

    /** Loads the model while the user types the first question. */
    fun openAsk() {
        ask?.warmUp()
    }

    /** Asks about the photo, or the video's scene playing now; the answered turns before it go along. */
    fun askAbout(item: TimelineItem, question: String) {
        val library = ask ?: return
        if (question.isBlank()) return
        val frameMs = playing.value?.takeIf { it.first == item.assetId }?.second?.currentPosition
        val earlier = _turns.value.mapNotNull { turn -> (turn.answer as? AskResult.Answered)?.let { turn.question to it.text } }
        // A failed turn is asked again rather than kept.
        _turns.update { turns -> turns.filterNot { it.answer is AskResult.Failed || it.answer is AskResult.NeedsConsent } + AskTurn(question.trim()) }
        asking?.cancel()
        asking = viewModelScope.launch {
            val answer = library.askAbout(
                question, item, frameMs, memos.value.map { it.current.text }, edits.value.takenAtMs ?: item.sortTimeMs, placeName.value, earlier,
            ) { so -> _turns.update { it.dropLast(1) + it.last().copy(partial = so.text, thought = so.thought) } }
            _turns.update { it.dropLast(1) + it.last().copy(answer = answer, partial = "", thought = "") }
        }
    }

    fun closeAsk() {
        asking?.cancel()
        _turns.value = emptyList()
    }

    fun setFavorite(item: TimelineItem, favorite: Boolean) {
        viewModelScope.launch { mark?.setFavorite(listOf(item), favorite) }
    }

    // The page's file as last read, so a new edit records the value it was made against (ADR-0007).
    private var fileRead: Pair<String, MediaDetails>? = null

    private fun applyEdit(item: TimelineItem, change: suspend EditMetadata.() -> Unit) {
        val metadata = metadata ?: return
        viewModelScope.launch {
            metadata.change()
            fileRead?.takeIf { it.first == item.assetId }?.let { metadata.compareWithFile(item.assetId, it.second) }
        }
    }

    /** null goes back to the file's value. */
    fun setTakenAt(item: TimelineItem, takenAtMs: Long?) = applyEdit(item) { setTakenAt(item.assetId, takenAtMs) }

    fun setLocation(item: TimelineItem, edit: FieldEdit<GeoPoint>?) = applyEdit(item) { setLocation(item.assetId, edit) }

    fun setDescription(item: TimelineItem, edit: FieldEdit<String>?) = applyEdit(item) { setDescription(item.assetId, edit) }

    /** Keeps the user's value over the one another app wrote into the file since (INT-002). */
    fun keepEdit(item: TimelineItem, field: MetadataField) = applyEdit(item) { keepEdit(item.assetId, field) }

    /** Whether the page on screen takes its edits into the file itself, and into a copy (ADR-0030). */
    data class FileWrite(val toFile: Boolean = false, val toCopy: Boolean = false)

    val fileWrite: StateFlow<FileWrite> = combine(currentItem, format) { item, format ->
        FileWrite(item != null && writer?.canWriteFile(item, format) == true, item != null && writer?.canSaveCopy(item) == true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FileWrite())

    /** The write of the page on screen whose file did not read back as written, for the user to restore or keep (AC-008). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val writeToCheck: StateFlow<String?> = current
        .flatMapLatest { id -> if (id == null || writer == null) flowOf(null) else writer.recoveryRequired(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _cloudTrashed = MutableSharedFlow<CloudTrashed>(extraBufferCapacity = 1)
    val cloudTrashed: SharedFlow<CloudTrashed> = _cloudTrashed.asSharedFlow()

    fun trashCloud(item: TimelineItem) {
        viewModelScope.launch { _cloudTrashed.emit(trashInCloud(trashCloud, listOf(item))) }
    }

    enum class FileOutcome { WRITTEN, NOT_WRITTEN, CHECK_FAILED, RESTORED, NOT_RESTORED, COPY_SAVED, COPY_NOT_SAVED }

    private val _fileOutcomes = MutableSharedFlow<FileOutcome>(extraBufferCapacity = 1)
    val fileOutcomes: SharedFlow<FileOutcome> = _fileOutcomes.asSharedFlow()

    /** Writes the chosen edits into the file; the caller holds the OS write grant (MET-003). */
    fun writeToFile(item: TimelineItem, fields: Set<MetadataField>) = changeFile(item) {
        when (write(item, fields)) {
            FileWriteResult.WRITTEN -> FileOutcome.WRITTEN
            FileWriteResult.NOT_WRITTEN -> FileOutcome.NOT_WRITTEN
            FileWriteResult.CHECK_FAILED -> FileOutcome.CHECK_FAILED
        }
    }

    /** Puts back the file as it was before the write; the caller holds the OS write grant. */
    fun restoreFile(item: TimelineItem, operationId: String) = changeFile(item) {
        if (restore(item, operationId)) FileOutcome.RESTORED else FileOutcome.NOT_RESTORED
    }

    fun keepFile(operationId: String) {
        viewModelScope.launch { writer?.keepFile(operationId) }
    }

    fun saveCopy(item: TimelineItem, removeLocation: Boolean) {
        val writer = writer ?: return
        viewModelScope.launch { _fileOutcomes.emit(if (writer.saveCopy(item, removeLocation)) FileOutcome.COPY_SAVED else FileOutcome.COPY_NOT_SAVED) }
    }

    private fun changeFile(item: TimelineItem, change: suspend WriteMetadataToFile.() -> FileOutcome) {
        val writer = writer ?: return
        viewModelScope.launch {
            _fileOutcomes.emit(writer.change())
            fileWrites.value++
            if (_details.value is Details.Shown) showDetails(item)
        }
    }

    fun setRating(item: TimelineItem, rating: Int?) {
        viewModelScope.launch { mark?.setRating(item.assetId, rating) }
    }

    sealed interface Start {
        data object Loading : Start
        data object NotFound : Start
        data class At(val index: Int) : Start
    }

    private val _start = MutableStateFlow<Start>(Start.Loading)
    val start: StateFlow<Start> = _start.asStateFlow()

    val items: Flow<PagingData<TimelineItem>> = flow {
        val index = (_start.first { it is Start.At } as Start.At).index
        emitAll(
            Pager(PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true), initialKey = max(0, index - PAGE_SIZE / 2)) {
                TimelinePagingSource(getPage, query)
            }.flow,
        )
    }.cachedIn(viewModelScope)

    private var player: Player? = null

    /** The asset shown in the player, with its player; null shows the still frame. */
    private val _playing = MutableStateFlow<Pair<String, Player>?>(null)
    val playing: StateFlow<Pair<String, Player>?> = _playing.asStateFlow()

    init {
        viewModelScope.launch {
            val index = getPage.indexOf(assetId, query)
            _start.value = index?.let { Start.At(it) } ?: Start.NotFound
            if (index != null && startPositionMs != null) {
                getPage(index, 1, query).firstOrNull()?.takeIf { it.kind == MediaKind.VIDEO }?.let { play(it, startPositionMs) }
            }
        }
    }

    sealed interface Details {
        data object Hidden : Details
        data object Loading : Details
        data class Shown(val result: MediaDetailsResult) : Details
    }

    private val _details = MutableStateFlow<Details>(Details.Hidden)
    val details: StateFlow<Details> = _details.asStateFlow()

    /** Reads the file each time, so a newly granted location permission shows up (PRD MET-001). */
    fun showDetails(item: TimelineItem) {
        val reader = getDetails ?: return
        _details.value = Details.Loading
        viewModelScope.launch { _details.value = Details.Shown(reader(item)) }
    }

    fun hideDetails() {
        _details.value = Details.Hidden
    }

    fun play(item: TimelineItem, fromMs: Long = 0) {
        val p = player ?: newPlayer().also { player = it }
        p.setMediaItem(MediaItem.fromUri(item.contentUri), fromMs)
        p.prepare()
        p.playWhenReady = true
        _playing.value = item.assetId to p
    }

    /** Back to the still frame, e.g. after swiping to another page. */
    fun stop() {
        player?.stop()
        _playing.value = null
    }

    /** Keeps the position and the player on screen, e.g. while the app is in the background. */
    fun pause() {
        player?.pause()
    }

    override fun onCleared() {
        player?.release()
        player = null
    }

    private companion object {
        const val PAGE_SIZE = 30
    }
}
