package dev.irohaco.feature.timeline.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.GetTimelinePage
import dev.irohaco.core.application.ManageCollections
import dev.irohaco.core.application.ShownSources
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.Album
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.Tag
import dev.irohaco.core.designsystem.component.MediaThumbnail
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.core.domain.isValidName
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.SourcesSheet
import dev.irohaco.feature.timeline.TagSearch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumsViewModel(
    getPage: GetTimelinePage,
    private val collections: ManageCollections,
    /** The place the cards count, shared with the other tabs (ADR-0035); null counts everywhere. */
    private val sources: ShownSources? = null,
) : ViewModel() {
    val accounts: StateFlow<List<CloudAccount>> = (sources?.accounts ?: flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val place: StateFlow<String> = (sources?.place ?: flowOf(TimelineQuery.DEVICE))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TimelineQuery.DEVICE)

    fun setPlace(place: String) {
        viewModelScope.launch { sources?.setPlace(place) }
    }

    private val shownPlace: Flow<String?> = sources?.place ?: flowOf(null)

    val albums: StateFlow<List<Album>> = shownPlace.flatMapLatest { collections.albums(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val tags: StateFlow<List<Tag>> = shownPlace.flatMapLatest { collections.tags(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The favorites as an album card: count and the first item as cover. */
    val favorites: StateFlow<Album?> = combine(getPage.changes(), sources?.hidden ?: flowOf(emptySet())) { _, hidden ->
        val query = MediaList.Favorites.query(TimelineQuery(hiddenSources = hidden))
        Album(FAVORITES, "", getPage.count(query), getPage(0, 1, query).firstOrNull()?.contentUri)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun create(title: String) {
        viewModelScope.launch { collections.createAlbum(title) }
    }

    private companion object {
        const val FAVORITES = "favorites"
    }
}

/** The Albums tab: the favorites, the user's albums, then the most used tags; new albums come from the FAB (DESIGN §4.2). */
@Composable
fun AlbumsScreen(viewModel: AlbumsViewModel, onOpen: (MediaList) -> Unit, onOpenSettings: () -> Unit) {
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val place by viewModel.place.collectAsStateWithLifecycle()
    AlbumsContent(favorites, albums, onOpen, onOpenSettings, onCreate = viewModel::create, tags = tags, accounts = accounts, place = place, onPlace = viewModel::setPlace)
}

@Composable
internal fun AlbumsContent(
    favorites: Album?,
    albums: List<Album>,
    onOpen: (MediaList) -> Unit,
    onOpenSettings: () -> Unit,
    onCreate: (String) -> Unit,
    tags: List<Tag> = emptyList(),
    accounts: List<CloudAccount> = emptyList(),
    place: String = TimelineQuery.DEVICE,
    onPlace: (String) -> Unit = {},
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    BackHandler(enabled = drawer.isOpen) { drawerScope.launch { drawer.close() } }
    ModalNavigationDrawer(
        drawerContent = {
            SourcesSheet(accounts, place, { onPlace(it); drawerScope.launch { drawer.close() } }) {
                drawerScope.launch { drawer.close() }
                onOpenSettings()
            }
        },
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
    ) {
        AlbumsPage(favorites, albums, onOpen, onOpenSettings, onCreate, tags, onOpenSources = { drawerScope.launch { drawer.open() } })
    }
}

@Composable
private fun AlbumsPage(
    favorites: Album?,
    albums: List<Album>,
    onOpen: (MediaList) -> Unit,
    onOpenSettings: () -> Unit,
    onCreate: (String) -> Unit,
    tags: List<Tag>,
    onOpenSources: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var findingTag by rememberSaveable { mutableStateOf(false) }
    if (findingTag) {
        AllTags(tags, onOpen = { findingTag = false; onOpen(MediaList.Tag(it)) }) { findingTag = false }
    }
    if (creating) {
        NameDialog(
            title = stringResource(R.string.albums_create),
            label = stringResource(R.string.albums_name),
            onConfirm = {
                creating = false
                onCreate(it)
            },
            onDismiss = { creating = false },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.albums_title)) },
                navigationIcon = {
                    IconButton(onClick = onOpenSources) { Icon(painterResource(IrohacoIcons.Menu), stringResource(R.string.timeline_sources_open)) }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(painterResource(IrohacoIcons.Settings), stringResource(R.string.timeline_settings))
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { creating = true }) {
                Icon(painterResource(IrohacoIcons.Add), stringResource(R.string.albums_create))
            }
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(152.dp),
            contentPadding = PaddingValues(
                start = IrohacoSpacing.l,
                end = IrohacoSpacing.l,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 88.dp, // clear of the FAB
            ),
            horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
            verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.l),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "favorites") {
                CoverCard(stringResource(R.string.albums_favorites), favorites?.itemCount ?: 0, favorites?.coverUri) { onOpen(MediaList.Favorites) }
            }
            items(albums, key = { it.albumId }) { album ->
                CoverCard(album.title, album.itemCount, album.coverUri) { onOpen(MediaList.Album(album.albumId)) }
            }
            if (tags.isNotEmpty()) {
                fullLine("tags") {
                    Column {
                        Row(Modifier.fillMaxWidth().padding(end = IrohacoSpacing.s), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.library_tags),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f).padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s),
                            )
                            // Only the most used show here; every tag is a search away, however many there are.
                            TextButton(onClick = { findingTag = true }) { Text(stringResource(R.string.tags_all)) }
                        }
                        tags.sortedByDescending { it.itemCount }.take(TOP_TAGS).forEach { tag -> TagItem(tag) { onOpen(MediaList.Tag(it)) } }
                    }
                }
            }
        }
    }
}

private const val TOP_TAGS = 5

/** Every tag on a page of its own, most used first, narrowed by what is typed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AllTags(tags: List<Tag>, onOpen: (String) -> Unit, onClose: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.tags_all)) },
                    navigationIcon = { IconButton(onClick = onClose) { Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.viewer_back)) } },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).padding(horizontal = IrohacoSpacing.l)) {
                TagSearch(tags, name, { name = it }, R.string.tags_find, listModifier = Modifier.fillMaxSize()) { onOpen(it.tagId) }
            }
        }
    }
}

/** A card with a cover, a title and a count: an album, or a folder in the library's grid view. */
@Composable
internal fun CoverCard(title: String, count: Int, coverUri: String?, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.xs)) {
        MediaThumbnail(model = coverUri, contentDescription = "", selected = false, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            pluralStringResource(R.plurals.library_items, count, count),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Asks for one name, such as a new album's or a tag's (no "/" and not blank). */
@Composable
internal fun NameDialog(title: String, label: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit, initial: String = "") {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = isValidName(name)) { Text(stringResource(R.string.albums_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.timeline_cancel)) } },
    )
}

@IrohacoPreviews
@Composable
private fun AlbumsPreview() {
    IrohacoTheme(dynamicColor = false) {
        AlbumsContent(
            favorites = Album("favorites", "", 12, null),
            albums = listOf(Album("a1", "Holiday 2026", 48, null), Album("a2", "Family", 0, null)),
            tags = listOf(Tag("t1", "Beach", 12), Tag("t2", "Ramen", 30), Tag("t3", "Cat", 4), Tag("t4", "Snow", 1), Tag("t5", "Bike", 7), Tag("t6", "Trip", 20)),
            onOpen = {},
            onOpenSettings = {},
            onCreate = {},
        )
    }
}
