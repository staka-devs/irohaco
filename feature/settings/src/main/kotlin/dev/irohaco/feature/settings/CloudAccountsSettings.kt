package dev.irohaco.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.CloudAccounts
import dev.irohaco.core.application.CloudSignIn
import dev.irohaco.core.application.ImportGooglePhotos
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.VolumeState
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CloudAccountsViewModel(private val cloud: CloudAccounts) : ViewModel() {
    val accounts = cloud.accounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val services: Set<CloudService> get() = cloud.services
    val signIn = cloud.lastSignIn

    /** The sign-in page to open in the browser. */
    fun connect(service: CloudService): String = cloud.begin(service)

    /** Finishes Google ドライブ's sign-in on the system's own screen; [accessToken] is as in [CloudAccounts.finishWithToken]. */
    fun finishGoogle(accessToken: suspend () -> String?) {
        viewModelScope.launch { cloud.finishWithToken(CloudService.GOOGLE_DRIVE, accessToken) }
    }

    fun disconnect(volumeId: String) {
        viewModelScope.launch { cloud.disconnect(volumeId) }
    }

    fun dismissSignIn() = cloud.dismissSignIn()
}

/**
 * The cloud accounts on the library page; [onOpenPage] opens a sign-in page in Custom Tabs, and [onAuthorizeGoogle]
 * starts Google ドライブ's sign-in on the system's own screen (ADR-0035).
 */
@Composable
fun CloudAccountsSection(
    viewModel: CloudAccountsViewModel,
    onOpenPage: (String) -> Unit,
    onAuthorizeGoogle: () -> Unit,
    photosImport: ImportGooglePhotos.State? = null,
    onImportPhotos: () -> Unit = {},
    onDismissImport: () -> Unit = {},
) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val signIn by viewModel.signIn.collectAsStateWithLifecycle()
    CloudAccountsSettings(
        accounts = accounts,
        services = viewModel.services,
        signIn = signIn,
        onConnect = { if (it == CloudService.GOOGLE_DRIVE) onAuthorizeGoogle() else onOpenPage(viewModel.connect(it)) },
        onDisconnect = viewModel::disconnect,
        onDismissSignIn = viewModel::dismissSignIn,
        photosImport = photosImport,
        onImportPhotos = onImportPhotos,
        onDismissImport = onDismissImport,
    )
}

/**
 * Connected accounts, each with its service and whether it can be read. Disconnecting keeps the account's photos
 * and notes, marked as unreachable, so an account whose access ended is connected again from the same row.
 */
@Composable
internal fun CloudAccountsSettings(
    accounts: List<CloudAccount>,
    services: Set<CloudService>,
    signIn: CloudSignIn? = null,
    onConnect: (CloudService) -> Unit = {},
    onDisconnect: (String) -> Unit = {},
    onDismissSignIn: () -> Unit = {},
    photosImport: ImportGooglePhotos.State? = null,
    onImportPhotos: () -> Unit = {},
    onDismissImport: () -> Unit = {},
) {
    val snackbar = LocalSettingsSnackbar.current
    val connected = stringResource(R.string.settings_cloud_connected)
    val cancelled = stringResource(R.string.settings_cloud_cancelled)
    val failed = stringResource(R.string.settings_cloud_failed)
    LaunchedEffect(signIn) {
        signIn ?: return@LaunchedEffect
        snackbar(when (signIn) { CloudSignIn.CONNECTED -> connected; CloudSignIn.CANCELLED -> cancelled; CloudSignIn.FAILED -> failed })
        onDismissSignIn()
    }
    var adding by rememberSaveable { mutableStateOf(false) }
    var disconnecting by remember { mutableStateOf<CloudAccount?>(null) }
    if (adding) AddCloudAccountDialog(services, onDismiss = { adding = false }) { adding = false; onConnect(it) }
    disconnecting?.let { account ->
        AlertDialog(
            onDismissRequest = { disconnecting = null },
            title = { Text(stringResource(R.string.settings_cloud_disconnect_title)) },
            text = { Text(stringResource(R.string.settings_cloud_disconnect_body)) },
            confirmButton = {
                TextButton(onClick = { disconnecting = null; onDisconnect(account.volumeId) }) { Text(stringResource(R.string.settings_cloud_disconnect)) }
            },
            dismissButton = { TextButton(onClick = { disconnecting = null }) { Text(stringResource(R.string.settings_ai_cancel)) } },
        )
    }

    SectionTitle(R.string.settings_cloud)
    if (photosImport != null) GooglePhotosImport(photosImport, onImportPhotos, onDismissImport)
    if (services.isEmpty() && accounts.isEmpty()) {
        if (photosImport == null) ListItem { Text(stringResource(R.string.settings_cloud_unavailable), style = MaterialTheme.typography.bodyMedium) }
        return
    }
    accounts.forEach { account ->
        val unreachable = account.state == VolumeState.INACCESSIBLE
        ListItem(
            supportingContent = {
                Text(
                    stringResource(account.service.label()) + " · " + stringResource(account.state.label()),
                    color = if (unreachable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingContent = {
                when {
                    !unreachable -> TextButton(onClick = { disconnecting = account }) { Text(stringResource(R.string.settings_cloud_disconnect)) }
                    account.service in services -> TextButton(onClick = { onConnect(account.service) }) { Text(stringResource(R.string.settings_cloud_reconnect)) }
                }
            },
        ) { Text(account.name.ifEmpty { stringResource(account.service.label()) }) }
    }
    if (services.isNotEmpty()) {
        ListItem(
            leadingContent = { Icon(painterResource(IrohacoIcons.Add), contentDescription = null) },
            modifier = Modifier.selectable(selected = false, role = Role.Button) { adding = true },
        ) { Text(stringResource(R.string.settings_cloud_add)) }
    }
}

/** Copies photos the user picks in Google フォト to this device, the only way other apps can read them (ADR-0035). */
@Composable
private fun GooglePhotosImport(state: ImportGooglePhotos.State, onImport: () -> Unit, onDismiss: () -> Unit) {
    val snackbar = LocalSettingsSnackbar.current
    val resources = LocalContext.current.resources
    LaunchedEffect(state) {
        when (state) {
            is ImportGooglePhotos.State.Done -> snackbar(
                buildList {
                    add(resources.getQuantityString(R.plurals.settings_photos_import_saved, state.saved, state.saved))
                    if (state.already > 0) add(resources.getQuantityString(R.plurals.settings_photos_import_already, state.already, state.already))
                    if (state.failed > 0) add(resources.getQuantityString(R.plurals.settings_photos_import_failed_items, state.failed, state.failed))
                }.joinToString(" "),
            )
            ImportGooglePhotos.State.Failed -> snackbar(resources.getString(R.string.settings_photos_import_failed))
            else -> return@LaunchedEffect
        }
        onDismiss()
    }
    val busy = state is ImportGooglePhotos.State.Picking || state is ImportGooglePhotos.State.Saving
    ListItem(
        leadingContent = { Icon(painterResource(IrohacoIcons.Download), contentDescription = null) },
        supportingContent = {
            Text(
                when (state) {
                    ImportGooglePhotos.State.Picking -> stringResource(R.string.settings_photos_import_picking)
                    is ImportGooglePhotos.State.Saving -> stringResource(R.string.settings_photos_import_saving, state.done + 1, state.total)
                    else -> stringResource(R.string.settings_photos_import_body)
                },
            )
        },
        modifier = Modifier.selectable(selected = false, enabled = !busy, role = Role.Button, onClick = onImport),
    ) { Text(stringResource(R.string.settings_photos_import)) }
}

@Composable
private fun AddCloudAccountDialog(services: Set<CloudService>, onDismiss: () -> Unit, onConnect: (CloudService) -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(services.first()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_cloud_add)) },
        text = {
            Column(Modifier.selectableGroup()) {
                Text(stringResource(R.string.settings_cloud_add_body), style = MaterialTheme.typography.bodyMedium)
                CloudService.entries.filter { it in services }.forEach { service ->
                    ListItem(
                        leadingContent = { RadioButton(selected = service == chosen, onClick = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.selectable(selected = service == chosen, role = Role.RadioButton) { chosen = service },
                    ) { Text(stringResource(service.label())) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConnect(chosen) }) { Text(stringResource(R.string.settings_cloud_sign_in)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_ai_cancel)) } },
    )
}

internal fun CloudService.label() = when (this) {
    CloudService.PCLOUD -> R.string.settings_cloud_pcloud
    CloudService.GOOGLE_DRIVE -> R.string.settings_cloud_google_drive
    CloudService.DROPBOX -> R.string.settings_cloud_dropbox
    CloudService.ONEDRIVE -> R.string.settings_cloud_onedrive
}

private fun VolumeState.label() = when (this) {
    VolumeState.ONLINE -> R.string.settings_cloud_state_online
    VolumeState.OFFLINE -> R.string.settings_cloud_state_offline
    VolumeState.INACCESSIBLE -> R.string.settings_cloud_state_inaccessible
}

@IrohacoPreviews
@Composable
private fun CloudAccountsPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            Column {
                CloudAccountsSettings(
                    accounts = listOf(
                        CloudAccount("v1", CloudService.GOOGLE_DRIVE, "me@example.com", VolumeState.ONLINE),
                        CloudAccount("v2", CloudService.DROPBOX, "me@example.com", VolumeState.INACCESSIBLE),
                    ),
                    services = CloudService.entries.toSet(),
                    photosImport = ImportGooglePhotos.State.Saving(2, 5),
                )
            }
        }
    }
}

@IrohacoPreviews
@Composable
private fun CloudAccountsAddPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface { AddCloudAccountDialog(CloudService.entries.toSet(), onDismiss = {}, onConnect = {}) }
    }
}
