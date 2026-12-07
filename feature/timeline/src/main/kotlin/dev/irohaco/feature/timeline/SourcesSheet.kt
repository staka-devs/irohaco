package dev.irohaco.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.VolumeState
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.theme.IrohacoTheme

/**
 * The places the Photos tab and the search show (ADR-0035): this device and each connected account, checked to show.
 * "All" checks or unchecks every one and is in between when only some are checked; the last checked one cannot be
 * unchecked. With [single], as in the folders, one place is picked and every other is hidden.
 */
@Composable
internal fun SourcesSheet(
    accounts: List<CloudAccount>,
    hidden: Set<String>,
    onHidden: (Set<String>) -> Unit,
    single: Boolean = false,
    onAddAccount: () -> Unit,
) {
    val places = listOf(TimelineQuery.DEVICE) + accounts.map { it.volumeId }
    val shown = places.count { it !in hidden }
    ModalDrawerSheet {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.timeline_sources_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(start = 28.dp, top = 24.dp, bottom = 8.dp),
            )
            if (!single) AllPlaces(places, shown, onHidden)
            HorizontalDivider()
            @Composable
            fun Place(id: String, icon: Int, name: String, service: String?) {
                val checked = id !in hidden
                val enabled = single || !checked || shown > 1
                ListItem(
                    headlineContent = { Text(name) },
                    supportingContent = service?.let { { Text(it) } },
                    leadingContent = { Icon(painterResource(icon), null) },
                    trailingContent = {
                        if (single) RadioButton(checked, onClick = null) else Checkbox(checked, onCheckedChange = null, enabled = enabled)
                    },
                    modifier = if (single) {
                        Modifier.selectable(checked, role = Role.RadioButton) { onHidden(places.toSet() - id) }
                    } else {
                        Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { onHidden(if (it) hidden - id else hidden + id) }
                    },
                )
            }
            Place(TimelineQuery.DEVICE, IrohacoIcons.Smartphone, stringResource(R.string.timeline_sources_device), null)
            accounts.forEach { Place(it.volumeId, IrohacoIcons.Cloud, it.name, stringResource(it.service.label())) }
            HorizontalDivider()
            ListItem(
                headlineContent = { Text(stringResource(R.string.timeline_sources_add)) },
                leadingContent = { Icon(painterResource(IrohacoIcons.Add), null) },
                modifier = Modifier.clickable(role = Role.Button, onClick = onAddAccount),
            )
        }
    }
}

@Composable
private fun AllPlaces(places: List<String>, shown: Int, onHidden: (Set<String>) -> Unit) {
    // Never off, as one place always stays checked.
    val all = if (shown == places.size) ToggleableState.On else ToggleableState.Indeterminate
    // Unchecking "All" keeps this device, since one place always stays.
    ListItem(
        headlineContent = { Text(stringResource(R.string.timeline_sources_all)) },
        leadingContent = { Icon(painterResource(IrohacoIcons.Photo), null) },
        trailingContent = { TriStateCheckbox(all, onClick = null) },
        modifier = Modifier.triStateToggleable(all, enabled = places.size > 1, role = Role.Checkbox) {
            onHidden(if (all == ToggleableState.On) places.toSet() - TimelineQuery.DEVICE else emptySet())
        },
    )
}

internal fun CloudService.label() = when (this) {
    CloudService.GOOGLE_DRIVE -> R.string.timeline_sources_google_drive
    CloudService.DROPBOX -> R.string.timeline_sources_dropbox
    CloudService.ONEDRIVE -> R.string.timeline_sources_onedrive
    CloudService.PCLOUD -> R.string.timeline_sources_pcloud
}

@Preview
@Composable
private fun SourcesSheetPreview() {
    IrohacoTheme(dynamicColor = false) {
        SourcesSheet(
            accounts = listOf(
                CloudAccount("v1", CloudService.GOOGLE_DRIVE, "me@example.com", VolumeState.ONLINE),
                CloudAccount("v2", CloudService.DROPBOX, "Me", VolumeState.ONLINE),
            ),
            hidden = setOf("v2"),
            onHidden = {},
            onAddAccount = {},
        )
    }
}
