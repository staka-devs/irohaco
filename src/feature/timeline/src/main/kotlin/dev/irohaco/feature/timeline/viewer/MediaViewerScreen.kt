package dev.irohaco.feature.timeline.viewer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import coil3.compose.AsyncImage
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.style.TextAlign
import dev.irohaco.feature.timeline.rememberDateFormatter
import dev.irohaco.core.contracts.FieldEdit
import dev.irohaco.core.contracts.MetadataField
import dev.irohaco.core.domain.Detail
import dev.irohaco.core.domain.MediaDetailsResult
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.domain.MediaFormat
import coil3.request.ImageRequest
import coil3.video.videoFrameMillis
import coil3.gif.AnimatedImageDecoder
import android.provider.Settings
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.designsystem.component.VideoPlayer
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.motion.LocalSharedMediaScope
import dev.irohaco.core.designsystem.motion.rememberReducedMotion
import dev.irohaco.core.designsystem.motion.sharedMedia
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.core.designsystem.tokens.IrohacoViewerColors
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.TagDialog
import dev.irohaco.feature.timeline.rememberShareAction
import dev.irohaco.feature.timeline.shareIntent
import dev.irohaco.feature.timeline.CloudTrashDialog
import dev.irohaco.feature.timeline.inCloud
import dev.irohaco.feature.timeline.message
import dev.irohaco.feature.timeline.trashRequest
import dev.irohaco.feature.timeline.writeRequest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The full-screen photo viewer (PRD GAL-003, DESIGN §4.6). */
@Composable
fun MediaViewerScreen(
    viewModel: ViewerViewModel,
    onBack: () -> Unit,
    onFindSimilar: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    /** Opens a photo to change with an image model; null hides "Edit with AI". */
    onEditWithAi: ((TimelineItem) -> Unit)? = null,
) {
    val start by viewModel.start.collectAsStateWithLifecycle()
    val items = viewModel.items.collectAsLazyPagingItems()
    val playing by viewModel.playing.collectAsStateWithLifecycle()
    val details by viewModel.details.collectAsStateWithLifecycle()
    var detailsOf by remember { mutableStateOf<TimelineItem?>(null) }
    val marks by viewModel.marks.collectAsStateWithLifecycle()
    val format by viewModel.format.collectAsStateWithLifecycle()
    val location by viewModel.location.collectAsStateWithLifecycle()
    val placeName by viewModel.placeName.collectAsStateWithLifecycle()
    HdrWindow(format.hdr)
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val memos by viewModel.memos.collectAsStateWithLifecycle()
    val allTags by viewModel.allTags.collectAsStateWithLifecycle()
    val edits by viewModel.edits.collectAsStateWithLifecycle()
    val historyPlace by viewModel.historyPlace.collectAsStateWithLifecycle()
    var tagging by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MetadataField?>(null) }
    val fileWrite by viewModel.fileWrite.collectAsStateWithLifecycle()
    val writeToCheck by viewModel.writeToCheck.collectAsStateWithLifecycle()
    var writing by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var askingAbout by remember { mutableStateOf<TimelineItem?>(null) }
    askingAbout?.let { item ->
        val turns by viewModel.turns.collectAsStateWithLifecycle()
        val answerModels by viewModel.answerModels.collectAsStateWithLifecycle()
        AskSheet(
            turns = turns,
            isVideo = item.kind == MediaKind.VIDEO,
            models = answerModels,
            onChoose = viewModel::chooseAnswerModel,
            onEffort = viewModel::chooseAnswerEffort,
            onAsk = { viewModel.askAbout(item, it) },
            onOpenSettings = onOpenSettings,
            onDismiss = {
                askingAbout = null
                viewModel.closeAsk()
            },
        )
    }
    val fileDetails = ((details as? ViewerViewModel.Details.Shown)?.result as? MediaDetailsResult.Read)?.details
    detailsOf?.let { item ->
        val done = { editing = null }
        when (editing) {
            MetadataField.TAKEN -> TakenAtDialog(
                initialMs = edits.takenAtMs ?: item.sortTimeMs,
                onDismiss = done,
                onSave = { done(); viewModel.setTakenAt(item, it) },
            )
            MetadataField.DESCRIPTION -> DescriptionDialog(
                initial = when (val e = edits.description) {
                    is FieldEdit.Set -> e.value
                    FieldEdit.Removed -> ""
                    null -> (fileDetails?.description as? Detail.Value<String>)?.value.orEmpty()
                },
                onDismiss = done,
                onSave = { done(); viewModel.setDescription(item, it) },
            )
            MetadataField.LOCATION, null -> Unit // the location has its own page below
        }
    }
    val context = LocalContext.current
    val mapAllowed by viewModel.mapAllowed.collectAsStateWithLifecycle()
    val point = (location as? Detail.Value<GeoPoint>)?.value
    // The photo's place on the app's map, from "Show on map"; changing it and other map apps are in its menu.
    var mapOf by remember { mutableStateOf<TimelineItem?>(null) }
    var locating by remember { mutableStateOf<TimelineItem?>(null) }
    mapOf?.let { item ->
        if (point == null) {
            LaunchedEffect(Unit) { mapOf = null } // the place was cleared
        } else {
            PhotoMapPage(
                item = item,
                point = point,
                title = placeName,
                onBack = { mapOf = null },
                onMove = { locating = item },
                onOtherApp = { context.startActivity(mapIntent(point)) },
            )
        }
    }
    locating?.let { item ->
        val done = { locating = null }
        LocationEditor(
            initial = point,
            mapAllowed = mapAllowed,
            findPlaces = viewModel::findPlaces,
            onDismiss = done,
            onSave = { done(); viewModel.setLocation(item, it) },
        )
    }
    if (tagging) {
        TagDialog(
            tags = allTags,
            onAdd = { name ->
                tagging = false
                detailsOf?.let { viewModel.addTag(it, name) }
            },
            onDismiss = { tagging = false },
        )
    }
    val allowLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        detailsOf?.let(viewModel::showDetails) // read again: GPS may now be readable
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.pause() }
    val share = rememberShareAction(viewModel.sharing) { context.startActivity(shareIntent(it)) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var trashedUri by remember { mutableStateOf<Uri?>(null) }
    val trashedMessage = stringResource(R.string.viewer_trashed)
    val undoLabel = stringResource(R.string.timeline_undo)
    val sceneNotIndexed = stringResource(R.string.memo_scene_not_indexed)
    LaunchedEffect(viewModel) { viewModel.sceneNotIndexed.collect { snackbar.showSnackbar(sceneNotIndexed) } }
    // Writing to the file changes a file other apps may own, so the system asks the user first (MET-003).
    var afterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }
    val deniedMessage = stringResource(R.string.timeline_change_denied)
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) afterGrant?.invoke() else scope.launch { snackbar.showSnackbar(deniedMessage) }
        afterGrant = null
    }
    fun withWriteGrant(item: TimelineItem, action: () -> Unit) {
        // A cloud photo is written at its service, which needs no grant from the system.
        if (item.inCloud()) return action()
        afterGrant = action
        grant.launch(writeRequest(context, listOf(Uri.parse(item.contentUri))))
    }
    detailsOf?.let { item ->
        if (writing) {
            WriteToFileDialog(edits, onDismiss = { writing = false }) { fields ->
                writing = false
                withWriteGrant(item) { viewModel.writeToFile(item, fields) }
            }
        }
        if (copying) {
            SaveCopyDialog(onDismiss = { copying = false }) { removeLocation ->
                copying = false
                viewModel.saveCopy(item, removeLocation)
            }
        }
    }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) { viewModel.fileOutcomes.collect { snackbar.showSnackbar(resources.getString(it.message)) } }
    LaunchedEffect(viewModel) { viewModel.cloudTrashed.collect { snackbar.showSnackbar(it.message(resources)) } }
    var cloudTrash by remember { mutableStateOf<TimelineItem?>(null) }
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val shownText by viewModel.shownText.collectAsStateWithLifecycle()
    cloudTrash?.let { item ->
        CloudTrashDialog(listOf(item), accounts, onDismiss = { cloudTrash = null }) {
            cloudTrash = null
            viewModel.trashCloud(item)
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = trashedUri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val answer = snackbar.showSnackbar(trashedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
            if (answer == SnackbarResult.ActionPerformed) restore.launch(trashRequest(context, listOf(uri), trashed = false))
        }
    }
    MediaDetailsSheet(
        state = details,
        kind = detailsOf?.kind ?: MediaKind.IMAGE,
        onDismiss = viewModel::hideDetails,
        onAllowLocation = { allowLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) },
        rating = marks.rating,
        onRate = { rating -> detailsOf?.let { viewModel.setRating(it, rating) } },
        tags = tags,
        onAddTag = { tagging = true },
        onRemoveTag = { tagId -> detailsOf?.let { viewModel.removeTag(it, tagId) } },
        memos = {
            MemoSection(
                memos = memos,
                onAdd = { kind, text, atScene -> detailsOf?.let { viewModel.addMemo(it, kind, text, atScene) } },
                onEdit = viewModel::editMemo,
                onSearchable = viewModel::setMemoSearchable,
                onDelete = viewModel::deleteMemo,
                history = viewModel::memoHistory,
                isVideo = detailsOf?.kind == MediaKind.VIDEO,
            )
            TextSection(shownText, onCorrect = detailsOf?.takeIf { it.kind == MediaKind.IMAGE }?.let { item -> { viewModel.correctText(item, it) } })
        },
        edits = edits,
        onEdit = { if (it == MetadataField.LOCATION) locating = detailsOf else editing = it },
        onRevert = { field ->
            detailsOf?.let {
                when (field) {
                    MetadataField.TAKEN -> viewModel.setTakenAt(it, null)
                    MetadataField.LOCATION -> viewModel.setLocation(it, null)
                    MetadataField.DESCRIPTION -> viewModel.setDescription(it, null)
                }
            }
        },
        onKeep = { field -> detailsOf?.let { viewModel.keepEdit(it, field) } },
        fileActions = {
            FileWriteSection(
                edits = edits,
                fileWrite = fileWrite,
                writeToCheck = writeToCheck,
                locationReadable = fileDetails?.location != Detail.NoPermission,
                onAllowLocation = { allowLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) },
                onWrite = { writing = true },
                onSaveCopy = { copying = true },
                onRestore = { operation -> detailsOf?.let { item -> withWriteGrant(item) { viewModel.restoreFile(item, operation) } } },
                onKeepFile = viewModel::keepFile,
            )
        },
        historyPlace = { historyPlace?.let { review -> HistoryPlaceRow(review) { viewModel.decideHistoryPlace(review, it) } } },
    )
    Box(Modifier.fillMaxSize()) {
        when (val s = start) {
            ViewerViewModel.Start.NotFound -> LaunchedEffect(Unit) { onBack() } // the asset left the timeline meanwhile
            is ViewerViewModel.Start.At -> MediaViewerContent(
                items = items,
                startIndex = s.index,
                onBack = onBack,
                playing = playing,
                onPlay = viewModel::play,
                onPageChanged = { assetId -> if (playing != null && playing?.first != assetId) viewModel.stop() },
                onShowDetails = { item ->
                    detailsOf = item
                    viewModel.showDetails(item)
                },
                favorite = marks.favorite,
                onCurrentChanged = viewModel::showing,
                onToggleFavorite = { viewModel.setFavorite(it, !marks.favorite) },
                format = format,
                hasLocation = location is Detail.Value<GeoPoint>,
                placeName = placeName,
                onShare = { item -> share(listOf(item)) },
                onFindSimilar = { onFindSimilar(it.assetId) },
                onEditWithAi = onEditWithAi,
                onAsk = if (viewModel.canAsk) { item -> askingAbout = item; viewModel.openAsk() } else null,
                // Without the online map allowed (ADR-0011) the device's map app opens, as before.
                onShowOnMap = { item -> if (mapAllowed) mapOf = item else point?.let { context.startActivity(mapIntent(it)) } },
                onTrash = onTrash@{ item ->
                    if (item.inCloud()) {
                        cloudTrash = item
                        return@onTrash
                    }
                    trashedUri = Uri.parse(item.contentUri)
                    trash.launch(trashRequest(context, listOf(Uri.parse(item.contentUri)), trashed = true))
                },
            )
            ViewerViewModel.Start.Loading -> Box(Modifier.fillMaxSize().background(IrohacoViewerColors.background))
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

@Composable
internal fun MediaViewerContent(
    items: LazyPagingItems<TimelineItem>,
    startIndex: Int,
    onBack: () -> Unit,
    playing: Pair<String, Player>? = null,
    onPlay: (TimelineItem) -> Unit = {},
    onPageChanged: (assetId: String?) -> Unit = {},
    onShowDetails: (TimelineItem) -> Unit = {},
    favorite: Boolean = false,
    onCurrentChanged: (TimelineItem?) -> Unit = {},
    onToggleFavorite: (TimelineItem) -> Unit = {},
    format: MediaFormat = MediaFormat(),
    hasLocation: Boolean = false,
    placeName: String? = null,
    onShare: (TimelineItem) -> Unit = {},
    onFindSimilar: (TimelineItem) -> Unit = {},
    onShowOnMap: (TimelineItem) -> Unit = {},
    onTrash: (TimelineItem) -> Unit = {},
    /** null hides "Ask AI" (#201). */
    onAsk: ((TimelineItem) -> Unit)? = null,
    /** null hides "Edit with AI"; a video never shows it. */
    onEditWithAi: ((TimelineItem) -> Unit)? = null,
) {
    var current by remember { mutableStateOf<TimelineItem?>(null) }
    LaunchedEffect(current) { onCurrentChanged(current) }
    var chrome by rememberSaveable { mutableStateOf(true) }
    BackHandler(onBack = onBack)
    SystemBarsVisible(chrome)
    Box(Modifier.fillMaxSize().background(IrohacoViewerColors.background)) {
        if (items.itemCount > 0) {
            val pager = rememberPagerState(initialPage = startIndex.coerceAtMost(items.itemCount - 1)) { items.itemCount }
            val zoom = remember { ZoomState() }
            LaunchedEffect(pager.currentPage, items.itemCount) { current = items.peek(pager.currentPage) }
            val shared = LocalSharedMediaScope.current
            LaunchedEffect(pager.settledPage) {
                zoom.reset()
                // Going back moves the photo shown now into its cell, not the one first opened.
                items.peek(pager.settledPage)?.let { shared?.active?.value = it.assetId }
                onPageChanged(items.peek(pager.settledPage)?.assetId) // playback stays on the page it started on
            }
            // Swipes and pinches have actions TalkBack and switch access can reach (DESIGN §7, #251).
            val scope = rememberCoroutineScope()
            var pageSize by remember { mutableStateOf(Size.Zero) }
            val previous = stringResource(R.string.viewer_action_previous)
            val next = stringResource(R.string.viewer_action_next)
            val zoomIn = stringResource(R.string.viewer_action_zoom_in)
            val zoomOut = stringResource(R.string.viewer_action_zoom_out)
            HorizontalPager(
                state = pager,
                userScrollEnabled = !zoom.isZoomed,
                key = items.itemKey { it.assetId },
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .onSizeChanged { pageSize = it.toSize() }
                    .semantics {
                        customActions = listOfNotNull(
                            CustomAccessibilityAction(previous) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }; true }
                                .takeIf { pager.currentPage > 0 },
                            CustomAccessibilityAction(next) { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }; true }
                                .takeIf { pager.currentPage < items.itemCount - 1 },
                            CustomAccessibilityAction(if (zoom.isZoomed) zoomOut else zoomIn) { zoom.toggle(Offset.Zero, pageSize); true },
                        )
                    },
            ) { page ->
                val item = items[page]
                val player = playing?.takeIf { it.first == item?.assetId }?.second
                if (item != null && player != null) {
                    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { chrome = !chrome }) }) {
                        val context = LocalContext.current
                        VideoPlayer(
                            player,
                            showControls = chrome,
                            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                            scrubFrame = { positionMs, frameModifier ->
                                AsyncImage(
                                    model = ImageRequest.Builder(context).data(item.contentUri).videoFrameMillis(positionMs).build(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = frameModifier,
                                )
                            },
                        )
                    }
                } else {
                    MediaPage(
                        item = item,
                        // Videos are not zoomed; their page shows a frame and the play button.
                        zoom = if (page == pager.currentPage && item?.kind != MediaKind.VIDEO) zoom else null,
                        onTap = { chrome = !chrome },
                        onPlay = { item?.let(onPlay) },
                        // The probe looks at the page on screen only; its neighbours wait as stills.
                        animated = page == pager.currentPage && format.animated,
                    )
                }
            }
        }
        AnimatedVisibility(visible = chrome, enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.fillMaxWidth().background(IrohacoViewerColors.scrim).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.viewer_back), tint = IrohacoViewerColors.content)
                }
                val dateTimeFormatter = rememberDateFormatter("yMMMdEjm")
                Column(Modifier.weight(1f).padding(horizontal = IrohacoSpacing.s)) {
                    Text(
                        text = current?.let { dateTimeFormatter.format(Instant.ofEpochMilli(it.sortTimeMs).atZone(ZoneId.systemDefault())) } ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        color = IrohacoViewerColors.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (placeName != null) {
                        Text(placeName, style = MaterialTheme.typography.bodySmall, color = IrohacoViewerColors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                current?.let { item ->
                    IconButton(onClick = { onToggleFavorite(item) }) {
                        Icon(
                            painterResource(if (favorite) IrohacoIcons.FavoriteFilled else IrohacoIcons.Favorite),
                            stringResource(if (favorite) R.string.viewer_unfavorite else R.string.viewer_favorite),
                            tint = IrohacoViewerColors.content,
                        )
                    }
                    IconButton(onClick = { onShowDetails(item) }) {
                        Icon(painterResource(IrohacoIcons.Info), stringResource(R.string.details_open), tint = IrohacoViewerColors.content)
                    }
                    Box {
                        var menu by remember { mutableStateOf(false) }
                        IconButton(onClick = { menu = true }) {
                            Icon(painterResource(IrohacoIcons.MoreVert), stringResource(R.string.timeline_more), tint = IrohacoViewerColors.content)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            ViewerActionsMenu(
                                hasLocation = hasLocation,
                                onShare = { menu = false; onShare(item) },
                                onFindSimilar = { menu = false; onFindSimilar(item) },
                                onAsk = onAsk?.let { ask -> { menu = false; ask(item) } },
                                onEditWithAi = onEditWithAi?.takeIf { item.kind == MediaKind.IMAGE }?.let { edit -> { menu = false; edit(item) } },
                                onShowOnMap = { menu = false; onShowOnMap(item) },
                                onShowDetails = { menu = false; onShowDetails(item) },
                                onTrash = { menu = false; onTrash(item) },
                            )
                        }
                    }
                }
            }
            FormatLabels(format)
            }
        }
    }
}

/** The viewer's "more" menu (PRD GAL-013): share, the file's location, its details and the trash. */
@Composable
private fun ColumnScope.ViewerActionsMenu(
    hasLocation: Boolean,
    onShare: () -> Unit,
    onFindSimilar: () -> Unit,
    onShowOnMap: () -> Unit,
    onShowDetails: () -> Unit,
    onTrash: () -> Unit,
    onAsk: (() -> Unit)?,
    onEditWithAi: (() -> Unit)? = null,
) {
    if (onAsk != null) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.viewer_ask)) },
            leadingIcon = { Icon(painterResource(IrohacoIcons.SmartToy), contentDescription = null) },
            onClick = onAsk,
        )
    }
    if (onEditWithAi != null) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.viewer_edit_with_ai)) },
            leadingIcon = { Icon(painterResource(IrohacoIcons.Edit), contentDescription = null) },
            onClick = onEditWithAi,
        )
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.timeline_share)) },
        leadingIcon = { Icon(painterResource(IrohacoIcons.Share), contentDescription = null) },
        onClick = onShare,
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.viewer_find_similar)) },
        leadingIcon = { Icon(painterResource(IrohacoIcons.Search), contentDescription = null) },
        onClick = onFindSimilar,
    )
    if (hasLocation) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.viewer_show_on_map)) },
            leadingIcon = { Icon(painterResource(IrohacoIcons.Map), contentDescription = null) },
            onClick = onShowOnMap,
        )
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.details_open)) },
        leadingIcon = { Icon(painterResource(IrohacoIcons.Info), contentDescription = null) },
        onClick = onShowDetails,
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.timeline_delete)) },
        leadingIcon = { Icon(painterResource(IrohacoIcons.Delete), contentDescription = null) },
        onClick = onTrash,
    )
}

@Composable
private fun MediaPage(item: TimelineItem?, zoom: ZoomState?, onTap: () -> Unit, onPlay: () -> Unit, animated: Boolean = false) {
    var size by remember { mutableStateOf(Size.Zero) }
    val gestures = if (zoom == null) {
        Modifier.pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
    } else {
        Modifier
            .pointerInput(zoom) { detectZoom(zoom) }
            .pointerInput(zoom) {
                detectTapGestures(onTap = { onTap() }, onDoubleTap = { zoom.toggle(it - size.center(), size) })
            }
    }
    Box(
        Modifier.fillMaxSize().onSizeChanged { size = it.toSize() }.then(gestures),
        contentAlignment = Alignment.Center,
    ) {
        if (item == null) return@Box
        val context = LocalContext.current
        val description = stringResource(
            if (item.kind == MediaKind.VIDEO) R.string.viewer_video_description else R.string.viewer_photo_description,
        )
        var failed by remember(item.contentUri) { mutableStateOf(false) }
        // GAL-016: plays on its own unless the device asks for less motion; then it waits for the button.
        val reduceMotion = rememberReducedMotion()
        var playing by remember(item.contentUri, animated) { mutableStateOf(animated && !reduceMotion) }
        if (failed && item.kind == MediaKind.IMAGE) {
            // Better a reason than a blank page; the details sheet still opens from the bar.
            Text(
                stringResource(R.string.viewer_cannot_show),
                color = IrohacoViewerColors.content,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(IrohacoSpacing.xl),
            )
        }
        AsyncImage(
            onError = { failed = true },
            // Large enough to stay sharp when zoomed, bounded so huge photos do not exhaust memory.
            model = remember(item.contentUri, playing) {
                ImageRequest.Builder(context).data(item.contentUri).size(MAX_DECODE_PX)
                    // Frames are decoded one at a time by the platform, so a long animation does not pile up in memory.
                    .apply { if (playing) decoderFactory(AnimatedImageDecoder.Factory()) }
                    // The first frame, as without it; saying so lets a cloud video's still come from a small copy.
                    .apply { if (item.kind == MediaKind.VIDEO) videoFrameMillis(0) }
                    .build()
            },
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .sharedMedia(item.assetId)
                // Drawn zoomed within the page rather than as a scaled layer the size of several screens.
                .drawWithContent {
                    if (zoom == null || !zoom.isZoomed) return@drawWithContent drawContent()
                    clipRect {
                        withTransform({ translate(zoom.offset.x, zoom.offset.y); scale(zoom.scale, zoom.scale) }) { this@drawWithContent.drawContent() }
                    }
                },
        )
        if (zoom != null && !animated && item.kind == MediaKind.IMAGE) ZoomDetail(item.contentUri, zoom, size)
        if (animated && !playing) {
            IconButton(onClick = { playing = true }, modifier = Modifier.size(96.dp)) {
                Icon(
                    painterResource(IrohacoIcons.PlayCircleFilled),
                    contentDescription = stringResource(R.string.viewer_play_animation),
                    tint = IrohacoViewerColors.content,
                    modifier = Modifier.size(72.dp),
                )
            }
        }
        if (item.kind == MediaKind.VIDEO) {
            IconButton(onClick = onPlay, modifier = Modifier.size(96.dp)) {
                Icon(
                    painterResource(IrohacoIcons.PlayCircleFilled),
                    contentDescription = stringResource(R.string.viewer_play),
                    tint = IrohacoViewerColors.content,
                    modifier = Modifier.size(72.dp),
                )
            }
        }
    }
}

/** Two fingers zoom; once zoomed, one finger pans. At fit, one finger is left to the pager's swipe. */
private suspend fun PointerInputScope.detectZoom(zoom: ZoomState) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } >= 2 || zoom.isZoomed) {
                val bounds = size.toSize()
                zoom.transform(event.calculateZoom(), event.calculatePan(), event.calculateCentroid() - bounds.center(), bounds)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

private fun Size.center() = Offset(width / 2f, height / 2f)


/** Opens the device's map app at this point (PRD GAL-013); no app data about it is shown first. */
internal fun mapIntent(point: GeoPoint): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("geo:${point.latitude},${point.longitude}?q=${point.latitude},${point.longitude}"))

/** Hides the status and navigation bars while the overlays are hidden, and shows light icons on black. */
@Composable
private fun SystemBarsVisible(visible: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    DisposableEffect(visible) {
        val window = view.context.findActivity()?.window ?: return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(window, view)
        val lightBefore = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = false
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = lightBefore
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val MAX_DECODE_PX = 4096

@IrohacoPreviews
@Composable
private fun MediaViewerPreview() {
    IrohacoTheme(dynamicColor = false) {
        val items = flowOf(
            PagingData.from(listOf(TimelineItem("v1", MediaKind.VIDEO, "content://preview/v1", 0))),
        ).collectAsLazyPagingItems()
        MediaViewerContent(items, startIndex = 0, onBack = {}, hasLocation = true, placeName = "千代田区, 東京都")
    }
}

@IrohacoPreviews
@Composable
private fun ViewerMenuPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            Column { ViewerActionsMenu(hasLocation = true, onShare = {}, onFindSimilar = {}, onShowOnMap = {}, onShowDetails = {}, onTrash = {}, onAsk = {}) }
        }
    }
}

/** What the viewer can and cannot show of the current file (PRD GAL-009). */
@Composable
private fun FormatLabels(format: MediaFormat) {
    val labels = buildList {
        if (format.raw) add(stringResource(R.string.viewer_format_raw))
        if (format.hdr) add(stringResource(if (hdrDisplay()) R.string.viewer_format_hdr else R.string.viewer_format_hdr_sdr))
        if (format.motionPhoto) add(stringResource(R.string.viewer_format_motion_photo))
    }
    if (labels.isEmpty()) return
    Row(
        Modifier.padding(start = IrohacoSpacing.l, end = IrohacoSpacing.l, bottom = IrohacoSpacing.s),
        horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s),
    ) {
        labels.forEach { label ->
            Surface(shape = MaterialTheme.shapes.small, color = IrohacoViewerColors.scrim, contentColor = IrohacoViewerColors.content) {
                Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = IrohacoSpacing.s, vertical = IrohacoSpacing.xs))
            }
        }
    }
}

/** Whether this screen can show HDR; before Android 14 the gain map is never used. */
@Composable
private fun hdrDisplay(): Boolean {
    val context = LocalContext.current
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && context.display.isHdrSdrRatioAvailable
}

/** Switches the window to HDR while an HDR photo is on screen, and back when it leaves. */
@Composable
private fun HdrWindow(hdr: Boolean) {
    val activity = LocalActivity.current ?: return
    val supported = hdrDisplay()
    DisposableEffect(hdr, supported) {
        if (hdr && supported) activity.window.colorMode = ActivityInfo.COLOR_MODE_HDR
        onDispose { activity.window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT }
    }
}

private val ViewerViewModel.FileOutcome.message: Int
    get() = when (this) {
        ViewerViewModel.FileOutcome.WRITTEN -> R.string.file_written
        ViewerViewModel.FileOutcome.NOT_WRITTEN -> R.string.file_not_written
        ViewerViewModel.FileOutcome.CHECK_FAILED -> R.string.file_check_failed
        ViewerViewModel.FileOutcome.RESTORED -> R.string.file_restored
        ViewerViewModel.FileOutcome.NOT_RESTORED -> R.string.file_not_restored
        ViewerViewModel.FileOutcome.COPY_SAVED -> R.string.file_copy_saved
        ViewerViewModel.FileOutcome.COPY_NOT_SAVED -> R.string.file_copy_not_saved
    }
