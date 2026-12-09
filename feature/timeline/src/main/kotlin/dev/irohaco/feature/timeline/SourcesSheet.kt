package dev.irohaco.feature.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.VolumeState
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.theme.IrohacoTheme

/**
 * The one place the tabs show (ADR-0035): this device or one connected account, the chosen one highlighted. The rows
 * are drawer items, so they share the sheet's background.
 */
@Composable
internal fun SourcesSheet(accounts: List<CloudAccount>, place: String, onPlace: (String) -> Unit, onAddAccount: () -> Unit) {
    ModalDrawerSheet {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Text(
                stringResource(R.string.timeline_sources_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
            )
            @Composable
            fun Place(id: String, icon: Int, name: String, service: String?) = NavigationDrawerItem(
                label = {
                    Column {
                        Text(name)
                        if (service != null) Text(service, style = MaterialTheme.typography.bodySmall)
                    }
                },
                icon = { Icon(painterResource(icon), null) },
                selected = id == place,
                onClick = { onPlace(id) },
            )
            Place(TimelineQuery.DEVICE, IrohacoIcons.Smartphone, stringResource(R.string.timeline_sources_device), null)
            accounts.forEach { Place(it.volumeId, it.service.icon(), it.name, stringResource(it.service.label())) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            NavigationDrawerItem(
                label = { Text(stringResource(R.string.timeline_sources_add)) },
                icon = { Icon(painterResource(IrohacoIcons.Add), null) },
                selected = false,
                onClick = onAddAccount,
            )
        }
    }
}

/** The place left shown by [hidden], which hides every place but one. */
internal fun shownPlace(accounts: List<CloudAccount>, hidden: Set<String>): String =
    (listOf(TimelineQuery.DEVICE) + accounts.map { it.volumeId }).firstOrNull { it !in hidden } ?: TimelineQuery.DEVICE

/** Each service's own mark as a line icon, so the accounts tell apart at a glance. */
internal fun CloudService.icon() = when (this) {
    CloudService.GOOGLE_DRIVE -> IrohacoIcons.GoogleDrive
    CloudService.DROPBOX -> IrohacoIcons.Dropbox
    CloudService.ONEDRIVE -> IrohacoIcons.OneDrive
    CloudService.PCLOUD -> IrohacoIcons.PCloud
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
                CloudAccount("v3", CloudService.ONEDRIVE, "me@example.org", VolumeState.ONLINE),
                CloudAccount("v4", CloudService.PCLOUD, "me@example.net", VolumeState.ONLINE),
            ),
            place = "v1",
            onPlace = {},
            onAddAccount = {},
        )
    }
}
