package dev.irohaco.feature.settings

import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldDestinationItem
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.ModelInstallState
import dev.irohaco.core.contracts.ShareLocationPolicy
import dev.irohaco.core.designsystem.component.ThemeSwatch
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.core.designsystem.tokens.MaterialPalette
import dev.irohaco.core.designsystem.tokens.PaletteHue
import dev.irohaco.core.designsystem.tokens.PaletteShade
import dev.irohaco.core.domain.ThemeColor
import dev.irohaco.core.domain.ThemeContrast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings, in categories (DESIGN §2.1, §3, APP-001). Opened from the top app bars. */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    /** Opens the screen that imports the location history and checks its places (#174). */
    onOpenLocationHistory: () -> Unit = {},
    /** The license list the app build recorded (ADR-0033), as JSON. */
    licenses: suspend () -> String = { "" },
    /** The cloud accounts on the library page (ADR-0035). */
    cloudAccounts: @Composable () -> Unit = {},
) {
    val libraries by produceState(emptyList<LibraryLicense>()) { value = withContext(Dispatchers.IO) { parseLicenses(licenses()) } }
    val themeColor by viewModel.themeColor.collectAsStateWithLifecycle()
    val contrast by viewModel.contrast.collectAsStateWithLifecycle()
    val shareLocationPolicy by viewModel.shareLocationPolicy.collectAsStateWithLifecycle()
    val mapAllowed by viewModel.mapAllowed.collectAsStateWithLifecycle()
    val locationPin by viewModel.locationPin.collectAsStateWithLifecycle()
    val aiBackend by viewModel.aiBackend.collectAsStateWithLifecycle()
    val gpuCheck by viewModel.gpuCheck.collectAsStateWithLifecycle()
    val answerModel by viewModel.answerModel.collectAsStateWithLifecycle()
    val excludedFolders by viewModel.excludedFolders.collectAsStateWithLifecycle()
    val modelStates by viewModel.modelStates.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val indexing by viewModel.indexing.collectAsStateWithLifecycle()
    val optionsLookup by viewModel.optionsLookup.collectAsStateWithLifecycle()
    val modelList by viewModel.modelList.collectAsStateWithLifecycle()
    val keyIssue by viewModel.keyIssue.collectAsStateWithLifecycle()
    val indexFolders by viewModel.indexFolders.collectAsStateWithLifecycle()
    val indexTarget by viewModel.indexTarget.collectAsStateWithLifecycle()
    val lowCoverageVideos by viewModel.lowCoverageVideos.collectAsStateWithLifecycle()
    val pendingCount by viewModel.pendingCount.collectAsStateWithLifecycle()
    val pendingByPlace by viewModel.pendingByPlace.collectAsStateWithLifecycle()
    val unreadableCount by viewModel.unreadableCount.collectAsStateWithLifecycle()
    val autoIndex by viewModel.autoIndex.collectAsStateWithLifecycle()
    val chargingOnly by viewModel.chargingOnly.collectAsStateWithLifecycle()
    val needsRebuild by viewModel.needsRebuild.collectAsStateWithLifecycle()
    val preparing by viewModel.preparing.collectAsStateWithLifecycle()
    val startFailed by viewModel.startFailed.collectAsStateWithLifecycle()
    val remoteConnections by viewModel.remoteConnections.collectAsStateWithLifecycle()
    val egressGrants by viewModel.egressGrants.collectAsStateWithLifecycle()
    val modelTest by viewModel.modelTest.collectAsStateWithLifecycle()
    val remoteAnswerModels by viewModel.remoteAnswerModels.collectAsStateWithLifecycle()
    val connectionFailed by viewModel.connectionFailed.collectAsStateWithLifecycle()
    val remoteEmbeddingModels by viewModel.remoteEmbeddingModels.collectAsStateWithLifecycle()
    val embeddingModel by viewModel.embeddingModel.collectAsStateWithLifecycle()
    val remoteImageModels by viewModel.remoteImageModels.collectAsStateWithLifecycle()
    val imageModel by viewModel.imageModel.collectAsStateWithLifecycle()
    val pendingSend by viewModel.pendingSend.collectAsStateWithLifecycle()
    val exportTarget by viewModel.exportTarget.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val restoreSource by viewModel.restoreSource.collectAsStateWithLifecycle()
    val restoreState by viewModel.restoreState.collectAsStateWithLifecycle()
    val pickRestore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.pickRestoreSource(it.toString()) }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { viewModel.pickExportTarget(it.toString()) }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { viewModel.importModel(it.toString()) } }
    SettingsContent(
        onBack = onBack,
        ai = {
            // Building the index is what this page is opened for most; the model choices come after it.
            IndexingSettings(
                indexing = indexing,
                // A remote model needs no file on the device.
                modelReady = embeddingModel != null || viewModel.modelCatalog.any { modelStates[it.id] is ModelInstallState.Installed },
                folders = indexFolders,
                target = indexTarget,
                onTarget = viewModel::setIndexTarget,
                lowCoverageVideos = lowCoverageVideos,
                pendingCount = pendingCount,
                pendingByPlace = pendingByPlace,
                unreadableCount = unreadableCount,
                autoIndex = autoIndex,
                onAutoIndex = viewModel::setAutoIndex,
                chargingOnly = chargingOnly,
                onChargingOnly = viewModel::setChargingOnly,
                needsRebuild = needsRebuild,
                onStart = { folders, quality ->
                    // The job runs either way; without the permission only its progress notification is hidden.
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    viewModel.startIndex(folders, quality)
                },
                onPause = viewModel::pauseIndex,
                onResume = viewModel::resumeIndex,
                onCancel = viewModel::cancelIndex,
                onRetry = viewModel::retryIndex,
                preparing = preparing,
                onCancelPreparing = viewModel::cancelPreparing,
                startFailed = startFailed,
                onDismissStartFailed = viewModel::dismissStartFailed,
                pendingSend = pendingSend?.outgoing,
                onConfirmSend = viewModel::confirmSend,
                onDismissSend = viewModel::dismissSend,
            )
            AiSettings(
                models = viewModel.modelCatalog,
                states = modelStates,
                importResult = importResult,
                onDownload = { id ->
                    // The download runs either way; without the permission only its progress notification is hidden.
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    viewModel.downloadModel(id)
                },
                onImport = { pickModel.launch(arrayOf("application/octet-stream", "*/*")) },
                onDelete = viewModel::deleteModel,
                onPause = viewModel::pauseDownload,
                onCancel = viewModel::cancelDownload,
                backend = aiBackend,
                gpuCheck = gpuCheck,
                onSelectBackend = viewModel::selectAiBackend,
                answerModels = viewModel.answerModels,
                remoteAnswerModels = remoteAnswerModels,
                answerModel = answerModel,
                onSelectAnswerModel = viewModel::selectAnswerModel,
                remoteEmbeddingModels = remoteEmbeddingModels,
                embeddingModel = embeddingModel,
                onSelectEmbeddingModel = viewModel::selectEmbeddingModel,
                remoteImageModels = remoteImageModels,
                imageModel = imageModel,
                onSelectImageModel = viewModel::selectImageModel,
                connections = remoteConnections,
                modelTest = modelTest,
                onAddRemote = viewModel::addRemoteModel,
                onDismissModelTest = viewModel::dismissModelTest,
                onRemoveRemote = viewModel::removeModel,
                onMarkColor = viewModel::setMarkColor,
                onMarkImage = viewModel::setMarkImage,
                onSetParameters = viewModel::setModelParameters,
                optionsLookup = optionsLookup,
                onLookUpOptions = viewModel::lookUpOptions,
                onDismissOptions = viewModel::dismissOptions,
                modelList = modelList,
                onListModels = viewModel::listModels,
                onDismissModelList = viewModel::dismissModelList,
                keyIssue = keyIssue,
                onIssueKey = viewModel::issueKey,
                onKeyIssueSeen = viewModel::keyIssueSeen,
            )
        },
        display = { DisplaySettings(themeColor, contrast, viewModel::select, viewModel::selectContrast, locationPin, viewModel::setLocationPin) },
        about = { AboutSettings(libraries) },
        library = {
            LibrarySettings(excludedFolders, viewModel::showFolder)
            cloudAccounts()
            BackupSettings(
                state = exportState,
                target = exportTarget,
                onPick = { pickBackup.launch("irohaco-${java.time.LocalDate.now()}.irohaco") },
                onExport = viewModel::export,
                onDismiss = viewModel::dismissExport,
                restore = restoreState,
                restoreSource = restoreSource,
                onPickRestore = { pickRestore.launch(arrayOf("*/*")) },
                onOpenRestore = viewModel::openRestore,
                onApplyRestore = viewModel::applyRestore,
                onDismissRestore = viewModel::dismissRestore,
            )
        },
        privacy = {
            PrivacySettings(shareLocationPolicy, viewModel::selectShareLocationPolicy, mapAllowed, viewModel::setMapAllowed, onOpenLocationHistory)
            RemoteSettings(
                remoteConnections,
                egressGrants,
                viewModel::setEgress,
                viewModel::addConnection,
                viewModel::removeConnection,
                connectionFailed = connectionFailed,
                onDismissConnectionFailed = viewModel::dismissConnectionFailed,
                onRename = viewModel::renameConnection,
            )
        },
    )
}

/** Where a settings page says something that needs no answer, such as a backup that finished. */
internal val LocalSettingsSnackbar = staticCompositionLocalOf<(String) -> Unit> { {} }

/** The categories; each opens its own page, with the same name as its title, and says what can be set there. */
enum class SettingsCategory(@StringRes val title: Int, @StringRes val summary: Int, @DrawableRes val icon: Int) {
    DISPLAY(R.string.settings_display, R.string.settings_display_summary, IrohacoIcons.Visibility),
    LIBRARY(R.string.settings_library, R.string.settings_library_summary, IrohacoIcons.Folder),
    PRIVACY(R.string.settings_privacy, R.string.settings_privacy_summary, IrohacoIcons.Lock),
    AI(R.string.settings_ai, R.string.settings_ai_summary, IrohacoIcons.SmartToy),
    ABOUT(R.string.settings_about, R.string.settings_about_summary, IrohacoIcons.Info),
}

/**
 * The category list, and the chosen category beside it on Expanded widths or over it on narrower
 * ones (ListDetailPaneScaffold). Each category says in one line what it holds, not its values.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun SettingsContent(
    onBack: () -> Unit,
    display: @Composable () -> Unit,
    library: @Composable () -> Unit,
    privacy: @Composable () -> Unit,
    initial: SettingsCategory? = null,
    ai: @Composable () -> Unit = {},
    about: @Composable () -> Unit = {},
) {
    val navigator = rememberListDetailPaneScaffoldNavigator(initialDestinationHistory = initialHistory(initial))
    val scope = rememberCoroutineScope()
    val listHidden = navigator.scaffoldValue[ListDetailPaneScaffoldRole.List] == PaneAdaptedValue.Hidden
    val snackbar = remember { SnackbarHostState() }
    BackHandler(enabled = !navigator.canNavigateBack(), onBack = onBack)
    NavigableListDetailPaneScaffold(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(stringResource(R.string.settings_title)) },
                            navigationIcon = {
                                IconButton(onClick = onBack) { Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.settings_back)) }
                            },
                        )
                    },
                ) { padding ->
                    Column(Modifier.padding(padding)) {
                        SettingsCategory.entries.forEach { category ->
                            ListItem(
                                supportingContent = { Text(stringResource(category.summary), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = { Icon(painterResource(category.icon), contentDescription = null) },
                                modifier = Modifier.clickable { scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, category) } },
                            ) { Text(stringResource(category.title)) }
                        }
                    }
                }
            }
        },
        detailPane = {
            AnimatedPane {
                val category = navigator.currentDestination?.contentKey
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbar) },
                    topBar = {
                        TopAppBar(
                            title = { Text(category?.let { stringResource(it.title) }.orEmpty()) },
                            navigationIcon = {
                                if (listHidden) {
                                    IconButton(onClick = { scope.launch { navigator.navigateBack() } }) {
                                        Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.settings_back))
                                    }
                                }
                            },
                        )
                    },
                ) { padding ->
                    // Shown from the page's scope, so the message outlives what asked for it.
                    CompositionLocalProvider(LocalSettingsSnackbar provides { text: String -> scope.launch { snackbar.showSnackbar(text) } }) {
                    Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
                        when (category) {
                            SettingsCategory.DISPLAY -> display()
                            SettingsCategory.LIBRARY -> library()
                            SettingsCategory.PRIVACY -> privacy()
                            SettingsCategory.ABOUT -> about()
                            SettingsCategory.AI -> ai()
                            null -> Text(
                                stringResource(R.string.settings_pick_category),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(IrohacoSpacing.xl),
                            )
                        }
                    }
                }
                    }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
private fun initialHistory(initial: SettingsCategory?) =
    listOfNotNull(ThreePaneScaffoldDestinationItem<SettingsCategory>(ListDetailPaneScaffoldRole.List), initial?.let { ThreePaneScaffoldDestinationItem(ListDetailPaneScaffoldRole.Detail, it) })

/**
 * Folders hidden from the Photos tab (GAL-002), which the folder's own page in the Library hides;
 * each comes back here with one tap.
 */
@Composable
internal fun LibrarySettings(excludedFolders: List<FolderRef>, onShow: (FolderRef) -> Unit) {
    SectionTitle(R.string.settings_library_hidden_title)
    Text(
        stringResource(if (excludedFolders.isEmpty()) R.string.settings_library_none_hidden else R.string.settings_library_hidden_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s),
    )
    excludedFolders.forEach { folder ->
        ListItem(
            supportingContent = { Text(folder.relativePath.ifEmpty { "/" }) },
            leadingContent = { Icon(painterResource(IrohacoIcons.VisibilityOff), contentDescription = null) },
            trailingContent = { TextButton(onClick = { onShow(folder) }) { Text(stringResource(R.string.settings_library_show)) } },
        ) { Text(folder.relativePath.trimEnd('/').substringAfterLast('/').ifEmpty { folder.volumeId }) }
    }
}

private fun Color.toSeed() = ThemeColor.Seed(toArgb() and 0xFFFFFF)

/** Basic colours: the 500 shades of ten hues, apart enough to tell apart (APP-002). Blue is the default seed. */
private val BASIC: List<PaletteHue>
    get() = listOf(0, 1, 2, 4, 5, 8, 9, 13, 14, 16).map { MaterialPalette[it] }

/** The hue and shade holding [seed] in the full palette, or null when it is not a palette colour. */
private fun paletteShadeOf(seed: ThemeColor.Seed): Pair<Int, PaletteShade>? =
    MaterialPalette.withIndex().firstNotNullOfOrNull { (index, hue) -> hue.shades.firstOrNull { it.color.toSeed() == seed }?.let { index to it } }

/** Material's opacity for disabled content; a disabled Tab keeps its colours. */
internal const val DISABLED_ALPHA = 0.38f

/** Blue, the hue of the default seed. */
private const val BLUE = 5

/**
 * Theme colour and contrast (DESIGN §2.1, APP-002). The device's colours are used by default; turning
 * them off opens three tabs: the basic colours, the full palette of 19 hues and 14 shades, and any
 * colour by its code. Every choice applies at once.
 */
@Composable
internal fun DisplaySettings(
    themeColor: ThemeColor,
    contrast: ThemeContrast,
    onSelect: (ThemeColor) -> Unit,
    onSelectContrast: (ThemeContrast) -> Unit,
    locationPin: Boolean = true,
    onLocationPin: (Boolean) -> Unit = {},
) {
    val seed = themeColor as? ThemeColor.Seed
    val useDevice = seed == null
    val basic = BASIC.firstOrNull { it.main.toSeed() == seed }
    val inPalette = seed?.let(::paletteShadeOf)
    var tab by rememberSaveable {
        mutableIntStateOf(
            when {
                seed == null || basic != null -> 0
                inPalette != null -> 1
                else -> 2
            },
        )
    }
    SectionTitle(R.string.settings_theme_color)
    ListItem(
        trailingContent = { Switch(checked = useDevice, onCheckedChange = null) },
        // Off falls back to Blue 500, the default seed, until another colour is picked.
        modifier = Modifier.toggleable(useDevice, role = Role.Switch) { on -> onSelect(if (on) ThemeColor.Device else MaterialPalette[BLUE].main.toSeed()) },
    ) { Text(stringResource(R.string.settings_theme_color_device)) }
    SecondaryTabRow(selectedTabIndex = tab, modifier = Modifier.alpha(if (useDevice) DISABLED_ALPHA else 1f)) {
        listOf(R.string.settings_theme_color_basic, R.string.settings_theme_color_palette, R.string.settings_theme_color_code).forEachIndexed { index, label ->
            Tab(selected = tab == index, onClick = { tab = index }, enabled = !useDevice, text = { Text(stringResource(label)) })
        }
    }
    when (tab) {
        0 -> BasicColors(seed, enabled = !useDevice, onSelect)
        1 -> PaletteColors(seed, inPalette?.first, enabled = !useDevice, onSelect)
        else -> ColorCode(seed, enabled = !useDevice, onSelect)
    }
    if (!useDevice) {
        // The swatches carry no text; the one in use is named below them.
        Text(
            when {
                basic != null -> stringResource(basic.name)
                inPalette != null -> stringResource(R.string.settings_palette_shade, stringResource(MaterialPalette[inPalette.first].name), inPalette.second.label)
                else -> seed.toHex()
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s),
        )
        ThemePreview(Color(0xFF000000.toInt() or seed.rgb), Modifier.padding(horizontal = IrohacoSpacing.l))
    }

    SectionTitle(R.string.settings_contrast)
    Column(Modifier.selectableGroup()) {
        listOf(
            ThemeContrast.DEVICE to R.string.settings_contrast_device,
            ThemeContrast.STANDARD to R.string.settings_contrast_standard,
            ThemeContrast.MEDIUM to R.string.settings_contrast_medium,
            ThemeContrast.HIGH to R.string.settings_contrast_high,
        ).forEach { (value, label) -> RadioRow(label, contrast == value) { onSelectContrast(value) } }
    }

    SectionTitle(R.string.settings_timeline)
    ListItem(
        trailingContent = { Switch(checked = locationPin, onCheckedChange = null) },
        modifier = Modifier.toggleable(locationPin, role = Role.Switch, onValueChange = onLocationPin),
    ) { Text(stringResource(R.string.settings_location_pin)) }
}

@Composable
private fun BasicColors(seed: ThemeColor.Seed?, enabled: Boolean, onSelect: (ThemeColor) -> Unit) {
    // Centred as a block, so the room a row does not fill is split between both sides.
    Box(Modifier.fillMaxWidth().padding(IrohacoSpacing.l), contentAlignment = Alignment.TopCenter) {
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
            verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
        ) {
            BASIC.forEach { hue ->
                val value = hue.main.toSeed()
                ThemeSwatch(seed = hue.main, name = stringResource(hue.name), selected = seed == value, onClick = { onSelect(value) }, enabled = enabled)
            }
        }
    }
}

/** The 19 hues as a row of their 500 shades, and the 14 shades of the chosen hue below it. */
@Composable
private fun PaletteColors(seed: ThemeColor.Seed?, seedHue: Int?, enabled: Boolean, onSelect: (ThemeColor) -> Unit) {
    var hueIndex by rememberSaveable { mutableIntStateOf(seedHue ?: BLUE) }
    LazyRow(
        contentPadding = PaddingValues(IrohacoSpacing.l),
        horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
        modifier = Modifier.selectableGroup(),
    ) {
        itemsIndexed(MaterialPalette) { index, hue ->
            ThemeSwatch(seed = hue.main, name = stringResource(hue.name), selected = index == hueIndex, onClick = { hueIndex = index }, enabled = enabled)
        }
    }
    val hue = MaterialPalette[hueIndex]
    val hueName = stringResource(hue.name)
    Box(Modifier.fillMaxWidth().padding(horizontal = IrohacoSpacing.l), contentAlignment = Alignment.TopCenter) {
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
            verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
        ) {
            hue.shades.forEach { shade ->
                val value = shade.color.toSeed()
                ThemeSwatch(
                    seed = shade.color,
                    name = stringResource(R.string.settings_palette_shade, hueName, shade.label),
                    selected = seed == value,
                    onClick = { onSelect(value) },
                    enabled = enabled,
                )
            }
        }
    }
}

/** Any colour as #RRGGBB; only a valid code is applied. */
@Composable
private fun ColorCode(seed: ThemeColor.Seed?, enabled: Boolean, onSelect: (ThemeColor) -> Unit) {
    var text by rememberSaveable(seed) { mutableStateOf(seed?.toHex() ?: "#") }
    if (enabled) {
        ColorPicker(
            color = Color(0xFF000000.toInt() or (seed?.rgb ?: 0x2196F3)),
            onPick = { onSelect(it.toSeed()) },
            modifier = Modifier.padding(horizontal = IrohacoSpacing.l).padding(top = IrohacoSpacing.l),
        )
    }
    val invalid = text.length > 1 && ThemeColor.Seed.parseHex(text) == null
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            text = input
            ThemeColor.Seed.parseHex(input)?.let(onSelect)
        },
        enabled = enabled,
        label = { Text(stringResource(R.string.settings_custom_hex_label)) },
        isError = invalid,
        supportingText = if (invalid) ({ Text(stringResource(R.string.settings_custom_hex_error)) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        modifier = Modifier.fillMaxWidth().padding(IrohacoSpacing.l),
    )
}

/** What leaves the device: a shared photo's GPS (MET-003) and the online map (ADR-0011). */
@Composable
internal fun PrivacySettings(
    shareLocationPolicy: ShareLocationPolicy,
    onSelectShareLocationPolicy: (ShareLocationPolicy) -> Unit,
    mapAllowed: Boolean,
    onMapAllowed: (Boolean) -> Unit,
    onOpenLocationHistory: () -> Unit = {},
) {
    SectionTitle(R.string.settings_share_location)
    Column(Modifier.selectableGroup()) {
        listOf(
            ShareLocationPolicy.ASK to R.string.settings_share_location_ask,
            ShareLocationPolicy.STRIP to R.string.settings_share_location_strip,
            ShareLocationPolicy.KEEP to R.string.settings_share_location_keep,
        ).forEach { (value, label) -> RadioRow(label, shareLocationPolicy == value) { onSelectShareLocationPolicy(value) } }
    }

    SectionTitle(R.string.settings_map)
    ListItem(
        supportingContent = { Text(stringResource(R.string.settings_map_allow_summary)) },
        trailingContent = { Switch(checked = mapAllowed, onCheckedChange = null) },
        modifier = Modifier.toggleable(mapAllowed, role = Role.Switch, onValueChange = onMapAllowed),
    ) { Text(stringResource(R.string.settings_map_allow)) }

    SectionTitle(R.string.settings_location_history)
    ListItem(
        supportingContent = { Text(stringResource(R.string.settings_location_history_summary)) },
        modifier = Modifier.clickable(onClick = onOpenLocationHistory),
    ) { Text(stringResource(R.string.settings_location_history_open)) }
}

@Composable
internal fun SectionTitle(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = IrohacoSpacing.l, end = IrohacoSpacing.l, top = IrohacoSpacing.l, bottom = IrohacoSpacing.s),
    )
}

@Composable
private fun RadioRow(label: Int, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) { Text(stringResource(label)) }
}

@IrohacoPreviews
@Composable
private fun SettingsPalettePreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface { Column(Modifier.verticalScroll(rememberScrollState())) { DisplaySettings(ThemeColor.Seed(0x2196F3), ThemeContrast.DEVICE, {}, {}) } }
    }
}

@IrohacoPreviews
@Composable
private fun SettingsCategoriesPreview() {
    IrohacoTheme(dynamicColor = false) {
        SettingsContent(onBack = {}, display = {}, library = {}, privacy = {})
    }
}

@IrohacoPreviews
@Composable
private fun SettingsLibraryPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface { Column { LibrarySettings(listOf(FolderRef("external_primary", "Pictures/Screenshots/"), FolderRef("external_primary", "Download/")), {}) } }
    }
}

@IrohacoPreviews
@Composable
private fun SettingsPrivacyPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface { Column { PrivacySettings(ShareLocationPolicy.STRIP, {}, mapAllowed = true, {}) } }
    }
}

@Preview(name = "Expanded", device = "spec:width=1280dp,height=800dp,dpi=240")
@Composable
private fun SettingsExpandedPreview() {
    IrohacoTheme(dynamicColor = false) {
        SettingsContent(
            onBack = {},
            display = { DisplaySettings(ThemeColor.Device, ThemeContrast.STANDARD, {}, {}) },
            library = {},
            privacy = {},
            initial = SettingsCategory.DISPLAY,
        )
    }
}
