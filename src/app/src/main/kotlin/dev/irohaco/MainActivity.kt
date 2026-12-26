package dev.irohaco

import dev.irohaco.feature.timeline.LocalAreaPicker
import dev.irohaco.feature.timeline.library.AreaPicker
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.irohaco.core.designsystem.motion.rememberReducedMotion
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.irohaco.core.designsystem.component.LocalModelMarks
import dev.irohaco.core.designsystem.motion.LocalSharedMediaScope
import dev.irohaco.core.designsystem.motion.SharedMediaScope
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.theme.SchemeContrast
import dev.irohaco.core.domain.ThemeColor
import dev.irohaco.core.domain.ThemeContrast
import dev.irohaco.feature.settings.SettingsScreen
import dev.irohaco.feature.settings.CloudAccountsSection
import dev.irohaco.feature.settings.CloudAccountsViewModel
import androidx.browser.customtabs.CustomTabsIntent
import dev.irohaco.feature.settings.BackupViewModel
import dev.irohaco.feature.settings.IndexingViewModel
import dev.irohaco.feature.settings.SettingsViewModel
import dev.irohaco.feature.timeline.TimelineScreen
import dev.irohaco.feature.timeline.TimelineViewModel
import dev.irohaco.feature.timeline.library.AlbumsScreen
import dev.irohaco.feature.timeline.library.AlbumsViewModel
import dev.irohaco.feature.timeline.library.CollectionScreen
import dev.irohaco.feature.timeline.library.CollectionViewModel
import dev.irohaco.feature.timeline.library.IdentityScreen
import dev.irohaco.feature.timeline.library.IdentityViewModel
import dev.irohaco.feature.timeline.library.MediaList
import dev.irohaco.feature.timeline.library.FolderViewModel
import dev.irohaco.feature.timeline.library.LibraryScreen
import dev.irohaco.feature.timeline.library.LibraryViewModel
import dev.irohaco.feature.timeline.library.MapScreen
import dev.irohaco.feature.timeline.library.MapViewModel
import dev.irohaco.feature.timeline.library.TrashScreen
import dev.irohaco.feature.timeline.library.TrashViewModel
import dev.irohaco.feature.timeline.search.SearchScreen
import dev.irohaco.feature.timeline.search.SearchViewModel
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.domain.GeoBounds
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import dev.irohaco.feature.timeline.viewer.MediaViewerScreen
import dev.irohaco.feature.timeline.viewer.ViewerViewModel
import dev.irohaco.feature.timeline.ask.AskScreen
import dev.irohaco.feature.timeline.library.HistoryTab
import dev.irohaco.feature.timeline.library.LocationHistoryScreen
import dev.irohaco.feature.timeline.library.LocationHistoryViewModel
import dev.irohaco.feature.timeline.ask.AskViewModel
import dev.irohaco.feature.timeline.ask.ImageScreen
import dev.irohaco.feature.timeline.ask.ImageViewModel
import dev.irohaco.core.application.MakeImages
import dev.irohaco.core.application.ChatWithLibrary
import dev.irohaco.core.application.ReadQuery
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.ui.AccessibilityEventLimiter
import dev.irohaco.ui.IrohacoApp
import dev.irohaco.ui.ScreenViewModelStores
import dev.irohaco.ui.TopLevelDestination
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val container get() = (application as IrohacoApplication).container

    /** The viewer of a photo another app asked to show, such as a camera's thumbnail; the stack takes it once. */
    private val handedOver = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        container.resumeModelDownloads()
        if (savedInstanceState == null) review(intent)
        // Resume covers launch, returning from the permission dialog and returning from system settings.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                container.syncCatalog()
                container.prepareShare.cleanUp() // stale share-cache copies past their retention window (MET-003)
                container.indexLocations() // GPS of new files, a few at a time; pausing the app pauses it (GAL-017)
            }
        }
        setLimitedContent {
            val themeColor by container.themeColorSettings.observe().collectAsStateWithLifecycle(ThemeColor.Device)
            val contrast by container.themeColorSettings.observeContrast().collectAsStateWithLifecycle(ThemeContrast.DEVICE)
            IrohacoTheme(
                seedColor = (themeColor as? ThemeColor.Seed)?.let { Color(0xFF000000 or it.rgb.toLong()) },
                contrast = when (contrast) {
                    ThemeContrast.DEVICE -> null
                    ThemeContrast.STANDARD -> SchemeContrast.STANDARD
                    ThemeContrast.MEDIUM -> SchemeContrast.MEDIUM
                    ThemeContrast.HIGH -> SchemeContrast.HIGH
                },
            ) {
                val marks by container.modelMarks.marks.collectAsStateWithLifecycle(emptyMap())
                // The place filter's map, wherever the place chip is.
                val areaPicker: @Composable (GeoBounds?, String?, (GeoBounds?) -> Unit) -> Unit = { initial, lookFor, onDone ->
                    AreaPicker(viewModel { MapViewModel(container.browseMap) }, initial, lookFor, onDone = { onDone(it) }, onBack = { onDone(null) })
                }
                CompositionLocalProvider(LocalModelMarks provides marks, LocalAreaPicker provides areaPicker) {
                    // The first open of the database runs its schema and checks; it must not happen on the main thread
                    // when the first screen builds its ViewModel, so the screens wait for it here.
                    val databaseReady by produceState(false) {
                        withContext(Dispatchers.IO) { container.database }
                        value = true
                    }
                    if (!databaseReady) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                        return@CompositionLocalProvider
                    }
                    // Full-screen pages stack over the shell, which keeps its saved state (tab, scroll position) meanwhile.
                    var stack by rememberSaveable(saver = listSaver(save = { it.value }, restore = { mutableStateOf(it) })) {
                        mutableStateOf(listOf(Route.SHELL))
                    }
                    val open = { route: String -> stack = stack + route }
                    val back = { stack = stack.dropLast(1).ifEmpty { listOf(Route.SHELL) } }
                    val review by handedOver.collectAsStateWithLifecycle()
                    LaunchedEffect(review) {
                        review?.let { stack = listOf(Route.SHELL, it) }
                        handedOver.value = null
                    }
                    val shellState = rememberSaveableStateHolder()
                    val stores = viewModel { ScreenViewModelStores() }
                    val sharedMedia = remember { mutableStateOf<String?>(null) }
                    SharedTransitionLayout {
                        val reducedMotion = rememberReducedMotion()
                        AnimatedContent(
                            targetState = stack.last(),
                            // With animations off a page changes at once (DESIGN §2.4).
                            // Otherwise the same fade and scale AnimatedContent uses by default.
                            transitionSpec = {
                                if (reducedMotion) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    (fadeIn(tween(220, delayMillis = 90)) + scaleIn(tween(220, delayMillis = 90), initialScale = 0.92f)) togetherWith fadeOut(tween(90))
                                }
                            },
                            label = "route",
                        ) { target ->
                            CompositionLocalProvider(LocalSharedMediaScope provides SharedMediaScope(this@SharedTransitionLayout, this, sharedMedia)) {
                                if (target == Route.SHELL) {
                                    shellState.SaveableStateProvider(Route.SHELL) {
                                        Shell(
                                            onOpenMedia = { assetId, list ->
                                                sharedMedia.value = assetId
                                                open(Route.viewer(assetId, list))
                                            },
                                            onOpenList = { open(Route.list(it)) },
                                            onOpenCandidates = { open(Route.IDENTITY) },
                                            onOpenSettings = { open(Route.SETTINGS) },
                                            onOpenTrash = { open(Route.TRASH) },
                                            onPlayAt = { assetId, ms -> open(Route.playVideoAt(assetId, ms)) },
                                            onShowPhotos = { open(Route.photosFor(it)) },
                                            onShowMap = { open(Route.map(it)) },
                                            onOpenLocationHistory = { open(Route.locationHistory(it)) },
                                            onOpenUnplaced = { open(Route.unplaced(it)) },
                                        )
                                    }
                                } else {
                                    RouteScope(target, stores, isOpen = { it in stack }) {
                                        FullScreen(target, open, back)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Shell(
        onOpenMedia: (assetId: String, list: MediaList?) -> Unit,
        onOpenList: (MediaList) -> Unit,
        onOpenSettings: () -> Unit,
        onOpenCandidates: () -> Unit,
        onOpenTrash: () -> Unit,
        onPlayAt: (assetId: String, startMs: Long) -> Unit,
        onShowPhotos: (ReadQuery) -> Unit,
        onShowMap: (dates: Pair<Long, Long>) -> Unit,
        onOpenLocationHistory: (assetIds: List<String>) -> Unit,
        onOpenUnplaced: (dates: Pair<Long, Long>?) -> Unit,
    ) {
        // The search opens over the gallery from its bar, and closes back to it.
        var searching by rememberSaveable { mutableStateOf(false) }
        // A search's results on their way to the AI tab, taken up there once it opens.
        var askAbout by remember { mutableStateOf<Pair<String, ChatWithLibrary.Found>?>(null) }
        IrohacoApp { destination, go ->
            when (destination) {
                TopLevelDestination.PHOTOS -> if (searching) SearchScreen(
                    viewModel { SearchViewModel(container.searchMedia, container.manageCollections, sources = container.shownSources, chat = ChatWithLibrary(container.searchMedia, container.askLibrary), settings = container.searchSettings) },
                    onOpenMedia = { onOpenMedia(it, null) },
                    onPlayAt = onPlayAt,
                    onOpenSettings = onOpenSettings,
                    onClose = { searching = false },
                    onAskAbout = { query, found ->
                        askAbout = query to found
                        go(TopLevelDestination.AI)
                    },
                ) else TimelineScreen(
                    viewModel {
                        TimelineViewModel(
                            container.getTimelinePage,
                            container.getLibraryAccess,
                            container.organizeMedia,
                            container::syncCatalog,
                            container.browseLibrary.excludedFolders(),
                            container.markMedia,
                            container.manageCollections,
                            container.timelineSettings,
                            container.prepareShare,
                            container.sharingSettings,
                            placeCounts = { container.searchMedia.placeCounts(includeInferred = it) },
                            sources = container.shownSources,
                            trashCloud = container::trashCloud,
                        )
                    },
                    onOpenMedia = { onOpenMedia(it, null) },
                    onOpenSettings = onOpenSettings,
                    onSearch = { searching = true },
                    onPlace = onOpenLocationHistory,
                )
                TopLevelDestination.ALBUMS -> AlbumsScreen(
                    viewModel { AlbumsViewModel(container.getTimelinePage, container.manageCollections, container.shownSources) },
                    onOpen = onOpenList,
                    onOpenSettings = onOpenSettings,
                )
                TopLevelDestination.LIBRARY -> LibraryScreen(
                    viewModel { LibraryViewModel(container.browseLibrary, reconcile = container.reconcileIdentity, sources = container.shownSources) },
                    folderViewModel = { folder ->
                        viewModel(key = "folder:${Route.list(MediaList.Folder(folder))}") {
                            FolderViewModel(container.getTimelinePage, container.browseLibrary, folder)
                        }
                    },
                    onOpenMedia = { assetId, folder -> onOpenMedia(assetId, MediaList.Folder(folder)) },
                    onOpenSettings = onOpenSettings,
                    onOpenCandidates = onOpenCandidates,
                    onOpenTrash = onOpenTrash,
                )
                TopLevelDestination.MAP -> MapScreen(
                    viewModel { MapViewModel(container.browseMap) },
                    onOpenArea = onOpenList,
                    onBack = null,
                    onOpenUnplaced = onOpenUnplaced,
                )
                TopLevelDestination.AI -> {
                    val ask = viewModel { AskViewModel(ChatWithLibrary(container.searchMedia, container.askLibrary, tools = container::libraryTools), container.askLibrary, container.askHistory) }
                    LaunchedEffect(askAbout) {
                        askAbout?.let { (query, found) -> ask.askAbout(query, found) }
                        askAbout = null
                    }
                    AskScreen(
                        ask,
                        onOpen = { hit -> hit.timestampMs?.let { onPlayAt(hit.item.assetId, it) } ?: onOpenMedia(hit.item.assetId, null) },
                        onOpenSettings = onOpenSettings,
                        onShowPhotos = onShowPhotos,
                        onShowMap = { from, until -> onShowMap(from to until) },
                        images = viewModel { ImageViewModel(container.makeImages) },
                    )
                }
            }
        }
    }

    @Composable
    private fun FullScreen(route: String, open: (String) -> Unit, onBack: () -> Unit) {
        when {
            route == Route.SETTINGS -> SettingsScreen(
                viewModel {
                    SettingsViewModel(
                        container.themeColorSettings, container.sharingSettings, container.mapSettings, container.browseLibrary,
                        container.manageModels, container::downloadModel, container.aiBackendChoice, container.askLibrary, container.timelineSettings,
                        container.manageEgress, container.embeddingModelSettings, container.modelMarks, container.makeImages, container.keySignIn,
                    )
                },
                viewModel {
                    IndexingViewModel(container.browseLibrary, container.indexJobs, container.planMediaIndex, container.indexSettings, container.searchByMeaning.spaces()) {
                        IndexingService.start(applicationContext, it)
                    }
                },
                viewModel { BackupViewModel(container.exportBackup, container.restoreBackup) },
                onBack,
                onOpenLocationHistory = { open(Route.locationHistory(emptyList())) },
                licenses = { resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { it.readText() } },
                cloudAccounts = {
                    val cloud = viewModel { CloudAccountsViewModel(container.cloudAccounts) }
                    val googleConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
                        cloud.finishGoogle { GoogleDriveAuthorization.tokenFrom(this@MainActivity, result.resultCode, result.data) }
                    }
                    // A token starts the import; a failed sign-in says so, and a cancelled one says nothing.
                    val importPhotos = { token: Result<String?> ->
                        when (val t = token.getOrNull()) {
                            null -> if (token.isFailure) container.importGooglePhotos.failed()
                            else -> container.importGooglePhotos(t) { uri -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
                        }
                    }
                    val photosConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
                        importPhotos(runCatching { GoogleDriveAuthorization.tokenFrom(this@MainActivity, result.resultCode, result.data) })
                    }
                    val photosImport by container.importGooglePhotos.state.collectAsStateWithLifecycle()
                    CloudAccountsSection(
                        cloud,
                        onOpenPage = { url -> CustomTabsIntent.Builder().build().launchUrl(this@MainActivity, Uri.parse(url)) },
                        onAuthorizeGoogle = {
                            lifecycleScope.launch {
                                val answer = runCatching { GoogleDriveAuthorization.authorize(this@MainActivity) }
                                val consent = answer.getOrNull()?.takeIf { it.hasResolution() }?.pendingIntent
                                if (consent != null) {
                                    googleConsent.launch(IntentSenderRequest.Builder(consent).build())
                                } else {
                                    cloud.finishGoogle { answer.getOrThrow().accessToken }
                                }
                            }
                        },
                        photosImport = photosImport.takeIf { GoogleDriveAuthorization.available(this@MainActivity) },
                        onImportPhotos = {
                            lifecycleScope.launch {
                                val answer = runCatching { GoogleDriveAuthorization.authorize(this@MainActivity, scope = GoogleDriveAuthorization.PHOTOS_PICKER) }
                                val consent = answer.getOrNull()?.takeIf { it.hasResolution() }?.pendingIntent
                                if (consent != null) {
                                    photosConsent.launch(IntentSenderRequest.Builder(consent).build())
                                } else {
                                    importPhotos(answer.map { it.accessToken ?: throw IllegalStateException("No token from Play services") })
                                }
                            }
                        },
                        onDismissImport = container.importGooglePhotos::dismiss,
                    )
                },
            )
            route == Route.IDENTITY -> IdentityScreen(viewModel { IdentityViewModel(container.reconcileIdentity) }, onBack)
            route == Route.TRASH -> TrashScreen(viewModel { TrashViewModel(container.browseTrash, container::syncCatalog) }, onBack)
            Route.isEditImage(route) -> ImageScreen(
                viewModel { ImageViewModel(container.makeImages, Route.parseEditImage(route)) },
                onBack,
                onOpenSettings = { open(Route.SETTINGS) },
            )
            Route.isMap(route) -> MapScreen(
                viewModel { MapViewModel(container.browseMap, startDates = Route.parseDates(route)) },
                onOpenArea = { open(Route.list(it)) },
                onBack = onBack,
                onOpenUnplaced = { open(Route.unplaced(it)) },
            )
            Route.isUnplaced(route) -> LocationHistoryScreen(
                viewModel { LocationHistoryViewModel(container.locationHistory, container.browseMap.allowed, startTab = HistoryTab.UNMATCHED, startDates = Route.parseDates(route)) },
                onBack,
            )
            Route.isLocationHistory(route) -> LocationHistoryScreen(
                viewModel { LocationHistoryViewModel(container.locationHistory, container.browseMap.allowed, Route.parseLocationHistory(route)) },
                onBack,
            )
            Route.isPhotosFor(route) -> SearchScreen(
                viewModel(key = route) {
                    SearchViewModel(container.searchMedia, container.manageCollections, initial = Route.parsePhotosFor(route), sources = container.shownSources, settings = container.searchSettings)
                },
                onOpenMedia = { open(Route.viewer(it)) },
                onPlayAt = { assetId, ms -> open(Route.playVideoAt(assetId, ms)) },
                onOpenSettings = { open(Route.SETTINGS) },
                onBackToChat = onBack,
            )
            Route.isSimilar(route) -> SearchScreen(
                viewModel { SearchViewModel(container.searchMedia, container.manageCollections, similarTo = Route.parseSimilar(route)) },
                onOpenMedia = { open(Route.viewer(it)) },
                onPlayAt = { assetId, ms -> open(Route.playVideoAt(assetId, ms)) },
                onOpenSettings = { open(Route.SETTINGS) },
                onBack = onBack,
            )
            Route.isList(route) -> {
                val list = Route.parseList(route)
                CollectionScreen(
                    viewModel { CollectionViewModel(container.getTimelinePage, container.manageCollections, list) },
                    onOpenMedia = { open(Route.viewer(it, list)) },
                    onBack = onBack,
                )
            }
            else -> {
                val viewer = Route.parseViewer(route)
                MediaViewerScreen(
                    viewModel {
                        val page = container.getTimelinePage
                        // From a folder, album or tag, swiping stays in it; from the timeline, it follows the timeline.
                        val query = viewer.list?.query(page.query.value) ?: page.query.value
                        ViewerViewModel(
                            page, viewer.assetId, viewer.startMs, container::newVideoPlayer, container.getMediaDetails, query,
                            container.markMedia, container.manageCollections, container.mediaFormatProbe,
                            container.browseMap, container.manageAnnotations, container.editMetadata, container.writeMetadataToFile,
                            container.askLibrary, container.locationHistory, container.prepareShare, container.sharingSettings,
                            trashCloud = container::trashCloud,
                            accounts = container.shownSources.accounts,
                            texts = container.textIndexStore,
                        )
                    },
                    onBack,
                    onFindSimilar = { open(Route.similar(it)) },
                    onOpenSettings = { open(Route.SETTINGS) },
                    onEditWithAi = { open(Route.editImage(MakeImages.Source.Photo(it.assetId, it.contentUri))) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        review(intent)
    }

    /** Opens the photo or video of a MediaStore URI; one the catalog does not know leaves the app as it is. */
    private fun review(intent: Intent) {
        val uri = intent.data?.takeIf { it.authority == MediaStore.AUTHORITY } ?: return
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 } ?: return
        lifecycleScope.launch {
            container.syncCatalog() // the camera saved it a moment ago, after the last sync
            container.assetOf(id)?.let { handedOver.value = Route.viewer(it) }
        }
    }

    /** Gives the route its own ViewModelStore and clears it when the route closes for good (not on rotation). */
    @Composable
    private fun RouteScope(route: String, stores: ScreenViewModelStores, isOpen: (String) -> Boolean, content: @Composable () -> Unit) {
        val owner = remember(route) { stores.owner(route) }
        val stillOpen by rememberUpdatedState(isOpen)
        // A page covered by another one (a folder under its viewer) keeps its ViewModels for the way back.
        DisposableEffect(route) {
            onDispose { if (!isChangingConfigurations && !stillOpen(route)) stores.clear(route) }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
    }
}

/**
 * Routes over the shell, kept as strings so they survive in saved state. A NUL separates the parts
 * of a list, because no id or path can contain one.
 */
object Route {
    const val SHELL = "shell"
    const val SETTINGS = "settings"
    const val IDENTITY = "identity"
    const val TRASH = "trash"
    private const val LOCATION_HISTORY = "location_history"
    private const val UNPLACED = "unplaced"
    private const val MAP = "map"
    private const val VIEWER = "viewer:"
    private const val LIST = "list:"
    private const val SIMILAR = "similar:"
    private const val PHOTOS_FOR = "photos_for:"
    private const val EDIT_IMAGE = "edit_image:"
    private const val SEP = '\u0000'

    data class Viewer(val assetId: String, val startMs: Long?, val list: MediaList?)

    /** The viewer over the timeline, or over a folder, album, tag or the favorites when [list] is given. */
    fun viewer(assetId: String, list: MediaList? = null) = VIEWER + assetId + list?.let { "$SEP${encode(it)}" }.orEmpty()

    /** PlayVideoAt (ARCHITECTURE §1.2): opens the viewer on a video and plays it from [startMs]. */
    fun playVideoAt(assetId: String, startMs: Long) = "$VIEWER$assetId@$startMs"

    /** Photos and video scenes like [assetId] (SRCH-001). */
    fun similar(assetId: String) = SIMILAR + assetId

    /** The photos a chat found, as a search page opened with the conditions the chat read. */
    fun photosFor(read: ReadQuery) =
        PHOTOS_FOR + listOf(read.fromMs?.toString().orEmpty(), read.untilMs?.toString().orEmpty(), read.kind?.name.orEmpty(), read.place.orEmpty(), read.rest).joinToString("$SEP")

    fun isPhotosFor(route: String) = route.startsWith(PHOTOS_FOR)

    fun parsePhotosFor(route: String): ReadQuery {
        val (from, until, kind, place, rest) = route.removePrefix(PHOTOS_FOR).split(SEP, limit = 5)
        return ReadQuery(rest, from.toLongOrNull(), until.toLongOrNull(), kind.takeIf { it.isNotEmpty() }?.let(MediaKind::valueOf), place = place.ifEmpty { null })
    }

    fun isSimilar(route: String) = route.startsWith(SIMILAR)

    /** A photo changed with an image model, opened from the viewer. */
    fun editImage(source: MakeImages.Source.Photo) = EDIT_IMAGE + source.assetId + SEP + source.contentUri

    fun isEditImage(route: String) = route.startsWith(EDIT_IMAGE)

    fun parseEditImage(route: String): MakeImages.Source.Photo =
        route.removePrefix(EDIT_IMAGE).split(SEP, limit = 2).let { (assetId, uri) -> MakeImages.Source.Photo(assetId, uri) }

    fun parseSimilar(route: String) = route.removePrefix(SIMILAR)

    fun parseViewer(route: String): Viewer {
        val parts = route.removePrefix(VIEWER).split(SEP, limit = 2)
        val head = parts[0]
        val at = head.lastIndexOf('@')
        val list = parts.getOrNull(1)?.let(::decode)
        return if (at < 0) Viewer(head, null, list) else Viewer(head.substring(0, at), head.substring(at + 1).toLongOrNull(), list)
    }

    /**
     * The places from the location history, of [assetIds] alone when some are given (#213).
     * shortcut: the ids ride in the saved route, so picking tens of thousands could exceed the saved-state limit; hand them over another way if that happens.
     */
    fun locationHistory(assetIds: List<String>) = LOCATION_HISTORY + assetIds.joinToString("") { "$SEP$it" }

    /** The photos with no place, taken in [dates] when given, as the map shows them. */
    fun unplaced(dates: Pair<Long, Long>?) = UNPLACED + dates?.let { (from, until) -> "$SEP$from$SEP$until" }.orEmpty()

    fun isUnplaced(route: String) = route.substringBefore(SEP) == UNPLACED

    /** The map over a chat, showing the period it read. */
    fun map(dates: Pair<Long, Long>) = "$MAP$SEP${dates.first}$SEP${dates.second}"

    fun isMap(route: String) = route.substringBefore(SEP) == MAP

    /** The days a map or the photos with no place opened on. */
    fun parseDates(route: String): Pair<Long, Long>? =
        datesIn(route.split(SEP).drop(1))

    fun isLocationHistory(route: String) = route.substringBefore(SEP) == LOCATION_HISTORY

    fun parseLocationHistory(route: String): Set<String>? = route.split(SEP).drop(1).toSet().ifEmpty { null }

    fun list(list: MediaList) = LIST + encode(list)

    fun isList(route: String) = route.startsWith(LIST)

    fun parseList(route: String): MediaList = decode(route.removePrefix(LIST))

    private fun encode(list: MediaList): String = when (list) {
        is MediaList.Folder -> "f$SEP${list.folder.volumeId}$SEP${list.folder.relativePath}"
        is MediaList.Album -> "a$SEP${list.albumId}"
        is MediaList.Tag -> "t$SEP${list.tagId}"
        MediaList.Favorites -> "v"
        is MediaList.Area -> listOf("g", list.bounds.south, list.bounds.west, list.bounds.north, list.bounds.east, if (list.inferred) 1 else 0).joinToString("$SEP") + encode(list.dates)
        is MediaList.Place -> "p$SEP${if (list.inferred) 1 else 0}$SEP${list.name}" + encode(list.dates)
    }

    private fun encode(dates: Pair<Long, Long>?) = dates?.let { (from, until) -> "$SEP$from$SEP$until" }.orEmpty()

    private fun datesIn(parts: List<String>): Pair<Long, Long>? =
        parts.mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 }?.let { (from, until) -> from to until }

    private fun decode(value: String): MediaList {
        if (value.startsWith("g$SEP")) {
            val parts = value.split(SEP).drop(1)
            val (south, west, north, east) = parts.take(4).map { it.toDouble() }
            return MediaList.Area(GeoBounds(south, west, north, east), inferred = parts.getOrNull(4) == "1", dates = datesIn(parts.drop(5)))
        }
        val parts = value.split(SEP, limit = 3)
        return when (parts[0]) {
            "f" -> MediaList.Folder(FolderRef(parts[1], parts.getOrElse(2) { "" }))
            "a" -> MediaList.Album(parts[1])
            "t" -> MediaList.Tag(parts[1])
            "p" -> parts[2].split(SEP).let { MediaList.Place(it[0], inferred = parts[1] == "1", dates = datesIn(it.drop(1))) }
            else -> MediaList.Favorites
        }
    }
}

/** Like setContent, but inside [AccessibilityEventLimiter], so a burst of accessibility events cannot kill the app. */
private fun ComponentActivity.setLimitedContent(content: @Composable () -> Unit) {
    val compose = ComposeView(this).apply { setContent(content) }
    setContentView(AccessibilityEventLimiter(this).apply { addView(compose) })
}
