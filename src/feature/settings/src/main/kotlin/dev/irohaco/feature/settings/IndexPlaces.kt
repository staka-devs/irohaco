package dev.irohaco.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.LibraryFolder
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.designsystem.component.IrohacoBottomSheet
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing

/**
 * What the index covers, as the places of the Photos tab's side sheet: this device, then each connected account, each
 * with what it still lacks. A row takes the whole place; its folder button opens its folders. A change is kept at once.
 */
@Composable
internal fun IndexPlaces(
    folders: List<LibraryFolder>,
    target: Set<String>?,
    pendingByPlace: Map<String, Int>,
    enabled: Boolean,
    onTarget: (Set<String>?) -> Unit,
) {
    val chosen = chosenOf(folders, target)
    // Every place checked is everything, so an account connected later is covered too.
    val choose = { next: Set<String> -> onTarget(next.takeIf { it != chosenOf(folders, null) }) }
    val places = placesOf(folders)
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    Column {
        Text(
            stringResource(R.string.settings_index_places),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = IrohacoSpacing.s).semantics { heading() },
        )
        places.forEach { (place, onPlace) ->
            PlaceRow(onPlace, chosen, pendingByPlace[place], enabled, onToggle = { choose(togglePlace(chosen, onPlace)) }, onOpen = { opened = place })
        }
    }
    places[opened]?.let { onPlace ->
        IrohacoBottomSheet(onDismiss = { opened = null }) { PlaceFolders(onPlace, chosen, enabled, choose) }
    }
}

@Composable
private fun PlaceRow(onPlace: List<LibraryFolder>, chosen: Set<String>, pending: Int?, enabled: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val first = onPlace.first()
    val service = first.service()
    val name = placeName(first)
    val state = placeState(chosen, onPlace)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .triStateToggleable(state, enabled = enabled, role = Role.Checkbox, onClick = onToggle)
            .heightIn(min = 64.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA),
    ) {
        Icon(painterResource(service?.icon() ?: if (first.accountName == null) IrohacoIcons.Smartphone else IrohacoIcons.Cloud), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            // One account name can be on several services, so it only follows the service's name.
            first.accountName?.takeIf { it.isNotEmpty() && service != null }?.let { Line(it) }
            // While a job runs the count is of before it; the job's own progress says how far it is.
            if (enabled) {
                when (pending) {
                    null -> Line(stringResource(R.string.settings_index_counting))
                    0 -> Line(stringResource(R.string.settings_index_place_done))
                    else -> Line(pluralStringResource(R.plurals.settings_index_place_pending, pending, pending), MaterialTheme.colorScheme.primary)
                }
            }
            if (state == ToggleableState.Indeterminate) {
                Line(pluralStringResource(R.plurals.settings_index_some_folders, onPlace.size, onPlace.count { it.folder.indexKey in chosen }, onPlace.size))
            }
        }
        IconButton(onClick = onOpen) { Icon(painterResource(IrohacoIcons.Folder), stringResource(R.string.settings_index_folders_of, name)) }
        TriStateCheckbox(state, onClick = null, enabled = enabled, modifier = Modifier.padding(start = IrohacoSpacing.s))
    }
}

@Composable
private fun Line(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

/** The folders of one place, the place itself on top to check or clear them all. */
@Composable
private fun PlaceFolders(onPlace: List<LibraryFolder>, chosen: Set<String>, enabled: Boolean, onChange: (Set<String>) -> Unit) {
    val state = placeState(chosen, onPlace)
    LazyColumn {
        item {
            Column(Modifier.padding(horizontal = IrohacoSpacing.xl).padding(bottom = IrohacoSpacing.s)) {
                Text(placeName(onPlace.first()), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                onPlace.first().accountName?.takeIf { it.isNotEmpty() }?.let { Line(it) }
            }
        }
        item {
            CheckRow(Modifier.triStateToggleable(state, enabled = enabled, role = Role.Checkbox) { onChange(togglePlace(chosen, onPlace)) }, checkbox = { TriStateCheckbox(state, onClick = null, enabled = enabled) }) {
                Text(stringResource(R.string.settings_index_all_folders), style = MaterialTheme.typography.titleMedium)
            }
        }
        items(onPlace, key = { it.folder.indexKey }) { folder ->
            val checked = folder.place in chosen || folder.folder.indexKey in chosen
            CheckRow(Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { onChange(toggleFolder(chosen, onPlace, folder)) }, checkbox = { Checkbox(checked, onCheckedChange = null, enabled = enabled) }) {
                Text(folder.folder.relativePath.trimEnd('/').ifEmpty { "/" }, style = MaterialTheme.typography.bodyLarge)
                val count = pluralStringResource(R.plurals.settings_index_folder_items, folder.itemCount, folder.itemCount)
                // One path can be on the storage and on a card.
                Line(if (folder.accountName == null) storageLabel(folder) + " · " + count else count)
            }
        }
    }
}

@Composable
private fun CheckRow(modifier: Modifier, checkbox: @Composable () -> Unit, text: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.l),
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = IrohacoSpacing.xl, vertical = IrohacoSpacing.s),
    ) {
        Column(Modifier.weight(1f)) { text() }
        checkbox()
    }
}

/** This device, or the service the account is on. */
@Composable
private fun placeName(folder: LibraryFolder): String {
    val account = folder.accountName ?: return stringResource(R.string.settings_index_device)
    return folder.service()?.let { stringResource(it.label()) } ?: account
}

@Composable
private fun storageLabel(folder: LibraryFolder): String =
    if (folder.volumeName == PRIMARY_VOLUME) stringResource(R.string.settings_index_internal) else stringResource(R.string.settings_index_sd_card, folder.volumeName)

private const val PRIMARY_VOLUME = "external_primary"

/** A cloud's volume is named after its service, as in "PCLOUD:123". */
private fun LibraryFolder.service(): CloudService? = CloudService.entries.firstOrNull { volumeName.startsWith("${it.name}:") }

private fun CloudService.icon() = when (this) {
    CloudService.GOOGLE_DRIVE -> IrohacoIcons.GoogleDrive
    CloudService.DROPBOX -> IrohacoIcons.Dropbox
    CloudService.ONEDRIVE -> IrohacoIcons.OneDrive
    CloudService.PCLOUD -> IrohacoIcons.PCloud
}

/** The folders under their place, this device first. */
private fun placesOf(folders: List<LibraryFolder>): Map<String, List<LibraryFolder>> =
    folders.sortedBy { it.place != TimelineQuery.DEVICE }.groupBy { it.place }

private fun placeState(chosen: Set<String>, onPlace: List<LibraryFolder>) = when {
    onPlace.first().place in chosen -> ToggleableState.On
    onPlace.any { it.folder.indexKey in chosen } -> ToggleableState.Indeterminate
    else -> ToggleableState.Off
}

/** The target as the rows show it: a place wholly chosen is its name alone. A bare path, from before folders named their place, is that path on every place. */
internal fun chosenOf(folders: List<LibraryFolder>, target: Set<String>?): Set<String> =
    folders.groupBy { it.place }.flatMap { (place, onPlace) ->
        val keys = onPlace.map { it.folder }.filter { target == null || place in target || it.indexKey in target || it.relativePath in target }.map { it.indexKey }
        if (keys.size == onPlace.size) listOf(place) else keys
    }.toSet()

/** Checks the whole place, or clears it when it was wholly checked. */
internal fun togglePlace(chosen: Set<String>, onPlace: List<LibraryFolder>): Set<String> {
    val place = onPlace.first().place
    val others = chosen - onPlace.mapTo(mutableSetOf()) { it.folder.indexKey } - place
    return if (place in chosen) others else others + place
}

/** Checks or clears one folder; the place turns into its other folders when one is cleared, and back when all are checked. */
internal fun toggleFolder(chosen: Set<String>, onPlace: List<LibraryFolder>, folder: LibraryFolder): Set<String> {
    val keys = onPlace.mapTo(mutableSetOf()) { it.folder.indexKey }
    val key = folder.folder.indexKey
    val before = if (folder.place in chosen) keys else chosen intersect keys
    val after = if (key in before) before - key else before + key
    return chosen - keys - folder.place + (if (after == keys) setOf(folder.place) else after)
}

internal val previewIndexFolders = listOf(
    LibraryFolder(FolderRef("v", "DCIM/Camera/"), PRIMARY_VOLUME, false, 120),
    LibraryFolder(FolderRef("s", "DCIM/Camera/"), "1234-abcd", false, 3400),
    LibraryFolder(FolderRef("g", "Photos/"), "GOOGLE_DRIVE:1", false, 10, accountName = "me@example.com"),
    LibraryFolder(FolderRef("p", "Photos/"), "PCLOUD:1", false, 41000, accountName = "me@example.com"),
    LibraryFolder(FolderRef("p", "Photos/.thumbnails/"), "PCLOUD:1", false, 4790, accountName = "me@example.com"),
)

@IrohacoPreviews
@Composable
private fun IndexPlacesPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            Column(Modifier.padding(horizontal = IrohacoSpacing.l)) {
                IndexPlaces(previewIndexFolders, setOf("device", "p:Photos/"), mapOf("device" to 0, "p" to 41065), enabled = true, onTarget = {})
            }
        }
    }
}

@IrohacoPreviews
@Composable
private fun PlaceFoldersPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface { PlaceFolders(previewIndexFolders.filter { it.place == "p" }, setOf("p:Photos/"), enabled = true, onChange = {}) }
    }
}
