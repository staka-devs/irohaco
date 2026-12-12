package dev.irohaco.feature.settings

import android.os.SystemClock
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.irohaco.core.application.ImageSpaces
import dev.irohaco.core.application.PlanMediaIndex
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.IndexJobProgress
import dev.irohaco.core.contracts.IndexJobState
import dev.irohaco.core.contracts.LibraryFolder
import dev.irohaco.core.contracts.PauseReason
import dev.irohaco.core.contracts.VideoQuality
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import kotlin.math.ceil

/** The job requested last, as the indexing section shows it. */
data class IndexingUi(val jobId: String, val progress: IndexJobProgress, val failedNames: List<String>, val pauseReason: PauseReason?)

/**
 * Settings > AI > index (DESIGN §4.5, §4.7, IDX-001, IDX-002): starts an index of every photo and video
 * or of chosen folders, videos sampled at the chosen quality (IDX-004), shows its progress, and pauses, resumes, cancels and retries it.
 * The folders chosen stay the index's target: the start button, the index of changes and search's coverage use them.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun IndexingSettings(
    indexing: IndexingUi?,
    modelReady: Boolean,
    folders: List<LibraryFolder>,
    lowCoverageVideos: Int,
    onStart: (Set<String>?, VideoQuality) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    /** Files and memos the index lacks or has at an older revision (IDX-005); null while counting. */
    pendingCount: Int? = null,
    /** Images no index takes: empty files and vector images. */
    unreadableCount: Int = 0,
    autoIndex: Boolean = false,
    onAutoIndex: (Boolean) -> Unit = {},
    chargingOnly: Boolean = false,
    onChargingOnly: (Boolean) -> Unit = {},
    /** The model file changed and the index has to be built again (ADR-0003). */
    needsRebuild: Boolean = false,
    /** The files to index are being listed; the job does not exist yet. */
    preparing: Boolean = false,
    onCancelPreparing: () -> Unit = {},
    /** The last start could not list the files or start the job. */
    startFailed: Boolean = false,
    onDismissStartFailed: () -> Unit = {},
    /** What an index would send to the remote model; nothing is sent until the user agrees (ARCHITECTURE §9.2). */
    pendingSend: PlanMediaIndex.Outgoing? = null,
    onConfirmSend: () -> Unit = {},
    onDismissSend: () -> Unit = {},
    /** The folders the index covers, as relative paths; null for every folder. */
    target: Set<String>? = null,
) {
    pendingSend?.let { outgoing ->
        AlertDialog(
            onDismissRequest = onDismissSend,
            title = { Text(stringResource(R.string.settings_index_send_title)) },
            text = {
                val size = Formatter.formatShortFileSize(LocalContext.current, outgoing.estimatedBytes)
                Text(stringResource(R.string.settings_index_send_body, outgoing.photos, outgoing.frames, outgoing.memos, size))
            },
            confirmButton = { TextButton(onClick = onConfirmSend) { Text(stringResource(R.string.settings_index_send)) } },
            dismissButton = { TextButton(onClick = onDismissSend) { Text(stringResource(R.string.settings_ai_cancel)) } },
        )
    }
    // Wrapped so that "every folder" (null) differs from "nothing to confirm".
    var confirming by remember { mutableStateOf<Target?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var quality by rememberSaveable { mutableStateOf(VideoQuality.BALANCED) }
    // The confirmation comes before the first index only (DESIGN §3).
    val start = { chosen: Set<String>? ->
        if (indexing == null) {
            confirming = Target(chosen)
        } else {
            onStart(chosen, quality)
        }
    }
    confirming?.let { target ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.settings_index_confirm_title)) },
            text = { Text(stringResource(R.string.settings_index_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { confirming = null; onStart(target.folders, quality) }) { Text(stringResource(R.string.settings_index_start)) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.settings_ai_cancel)) } },
        )
    }
    if (choosing) FolderChooser(folders, target.orEmpty(), onDismiss = { choosing = false }, onChoose = { choosing = false; start(it) })

    Column(
        verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.s),
        modifier = Modifier.padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.m),
    ) {
        Text(stringResource(R.string.settings_index), style = MaterialTheme.typography.titleMedium)
        Text(
            target?.let { keys -> stringResource(R.string.settings_index_target_some, targetLabels(keys, folders).joinToString(", ")) }
                ?: stringResource(R.string.settings_index_target_all),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val active = indexing?.progress?.state in ACTIVE
        if (indexing != null) JobProgress(indexing, onPause, onResume, onCancel, onRetry)
        if (lowCoverageVideos > 0) {
            Text(
                pluralStringResource(R.plurals.settings_index_low_coverage, lowCoverageVideos, lowCoverageVideos),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (needsRebuild) {
            Text(stringResource(R.string.settings_index_rebuild), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        if (preparing) {
            Text(stringResource(R.string.settings_index_preparing), style = MaterialTheme.typography.bodyLarge)
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancelPreparing) { Text(stringResource(R.string.settings_ai_cancel)) }
        }
        if (startFailed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_index_start_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismissStartFailed) { Text(stringResource(R.string.settings_index_dismiss)) }
            }
        }
        if (!active && !preparing) {
            if (!modelReady) {
                Text(stringResource(R.string.settings_index_needs_model), style = MaterialTheme.typography.bodyMedium)
            }
            // After the first index, the count says what pressing the button would still add (IDX-005).
            if (indexing != null && pendingCount != null && !needsRebuild) {
                Text(
                    if (pendingCount == 0) stringResource(R.string.settings_index_up_to_date)
                    else pluralStringResource(R.plurals.settings_index_pending, pendingCount, pendingCount),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (unreadableCount > 0) {
                Text(
                    pluralStringResource(R.plurals.settings_index_unreadable, unreadableCount, unreadableCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                SplitButtonLayout(
                    leadingButton = {
                        SplitButtonDefaults.LeadingButton(onClick = { start(target) }, enabled = modelReady) {
                            Text(stringResource(R.string.settings_index_start))
                        }
                    },
                    trailingButton = {
                        SplitButtonDefaults.TrailingButton(checked = menu, onCheckedChange = { menu = it }, enabled = modelReady) {
                            Icon(painterResource(IrohacoIcons.ExpandMore), stringResource(R.string.settings_index_choose_target))
                        }
                    },
                )
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.settings_index_all)) }, onClick = { menu = false; start(null) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.settings_index_folders)) }, onClick = { menu = false; choosing = true })
                    HorizontalDivider()
                    VideoQuality.entries.forEach { q ->
                        DropdownMenuItem(
                            text = { Text(stringResource(qualityLabel(q))) },
                            // A menu marks its choice with a check; the other keeps the space, so the labels line up.
                            leadingIcon = { Icon(painterResource(IrohacoIcons.Check), null, Modifier.alpha(if (q == quality) 1f else 0f)) },
                            onClick = { quality = q },
                            modifier = Modifier.semantics { selected = q == quality },
                        )
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
            modifier = Modifier.toggleable(autoIndex, role = Role.Switch, onValueChange = onAutoIndex).padding(vertical = IrohacoSpacing.s),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_index_auto), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.settings_index_auto_summary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = autoIndex, onCheckedChange = null)
        }
        // Applies only to the automatic index, so it follows that switch and is off while it is.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
            modifier = Modifier
                .toggleable(chargingOnly, enabled = autoIndex, role = Role.Switch, onValueChange = onChargingOnly)
                .padding(vertical = IrohacoSpacing.s)
                .alpha(if (autoIndex) 1f else DISABLED_ALPHA),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_index_charging_only), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.settings_index_charging_only_summary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = chargingOnly, onCheckedChange = null, enabled = autoIndex)
        }
    }
}

/** Material's opacity for disabled text. */
private const val DISABLED_ALPHA = 0.38f

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun JobProgress(
    indexing: IndexingUi,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
) {
    val p = indexing.progress
    val done = p.committed + p.failed + p.skipped
    val percent = if (p.total > 0) 100 * done / p.total else 0
    Text(stateLabel(p.state, indexing.pauseReason), style = MaterialTheme.typography.bodyLarge)
    if (p.state in ACTIVE) {
        LinearWavyProgressIndicator(progress = { if (p.total > 0) done.toFloat() / p.total else 0f }, modifier = Modifier.fillMaxWidth())
    }
    Text(stringResource(R.string.settings_index_counts, done, p.total, percent), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.settings_index_remaining, p.pending, p.failed), style = MaterialTheme.typography.bodyMedium)
    if (p.state == IndexJobState.RUNNING) {
        // The rate is measured from when this screen saw the job running, so a resume starts it over.
        val since = remember(indexing.jobId, p.state) { done to SystemClock.elapsedRealtime() }
        val left = minutesLeft(since.first, since.second, done, SystemClock.elapsedRealtime(), p.pending)
        Text(
            when {
                left == null -> stringResource(R.string.settings_index_eta_measuring)
                left < 60 -> stringResource(R.string.settings_index_eta_minutes, left)
                else -> stringResource(R.string.settings_index_eta_hours, left / 60, left % 60)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (p.frames > 0) Text(stringResource(R.string.settings_index_scenes, p.frames), style = MaterialTheme.typography.bodyMedium)
    // Each photo and video scene keeps one vector of 4-byte values; the database adds little on top.
    val bytes = p.total.toLong() * ImageSpaces.LOCAL.dimension * 4
    Text(
        stringResource(R.string.settings_index_storage, Formatter.formatShortFileSize(LocalContext.current, bytes)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        when (p.state) {
            IndexJobState.PLANNED, IndexJobState.RUNNING -> Button(onClick = { onPause(indexing.jobId) }) { Text(stringResource(R.string.settings_index_pause)) }
            // A job that failed (the model did not load) resumes where it stopped, like a paused one.
            IndexJobState.PAUSED, IndexJobState.FAILED -> Button(onClick = { onResume(indexing.jobId) }) { Text(stringResource(R.string.settings_index_resume)) }
            else -> Unit
        }
        if (p.state in ACTIVE) OutlinedButton(onClick = { onCancel(indexing.jobId) }) { Text(stringResource(R.string.settings_index_stop)) }
    }
    if (indexing.failedNames.isNotEmpty()) {
        Text(stringResource(R.string.settings_index_failed_list), style = MaterialTheme.typography.titleSmall)
        indexing.failedNames.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (p.state == IndexJobState.PARTIAL || p.state == IndexJobState.FAILED) {
            OutlinedButton(onClick = { onRetry(indexing.jobId) }) { Text(stringResource(R.string.settings_index_retry)) }
        }
    }
}

/**
 * Whole minutes left for [remaining] items at the rate the job went from [sinceDone] items at [sinceMs]
 * to [done] at [nowMs]; null until enough has gone by for the rate to settle (#179).
 * shortcut: one rate for photos and video frames, so it reads short while frames, which are slower, are left; weigh them apart if users find it off.
 */
internal fun minutesLeft(sinceDone: Int, sinceMs: Long, done: Int, nowMs: Long, remaining: Int): Long? {
    val went = done - sinceDone
    val elapsedMs = nowMs - sinceMs
    if (went < ETA_MIN_ITEMS || elapsedMs < ETA_MIN_MS) return null
    return ceil(remaining.toDouble() * elapsedMs / went / 60_000).toLong()
}

private const val ETA_MIN_ITEMS = 10
private const val ETA_MIN_MS = 30_000L

@Composable
private fun stateLabel(state: IndexJobState, reason: PauseReason?): String = stringResource(
    when (state) {
        IndexJobState.PLANNED, IndexJobState.RUNNING, IndexJobState.VERIFYING -> R.string.settings_index_running
        IndexJobState.PAUSING -> R.string.settings_index_pausing
        IndexJobState.PAUSED -> when (reason) {
            PauseReason.THERMAL -> R.string.settings_index_paused_thermal
            PauseReason.BATTERY -> R.string.settings_index_paused_battery
            null -> R.string.settings_index_paused
        }
        IndexJobState.SUCCEEDED -> R.string.settings_index_succeeded
        IndexJobState.PARTIAL -> R.string.settings_index_partial
        IndexJobState.FAILED -> R.string.settings_index_failed
        IndexJobState.CANCELLED -> R.string.settings_index_cancelled
    },
)

/** Picks the folders to index, under the place each is on; a folder is its [FolderRef.indexKey], as the index plans it. */
@Composable
private fun FolderChooser(folders: List<LibraryFolder>, initial: Set<String>, onDismiss: () -> Unit, onChoose: (Set<String>) -> Unit) {
    // A bare path is a target kept before folders named their place: it stands for that path on every place.
    var chosen by remember { mutableStateOf(folders.map { it.folder }.filter { it.indexKey in initial || it.relativePath in initial }.mapTo(mutableSetOf()) { it.indexKey }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_index_folders)) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                folders.groupBy { it.folder.volumeId }.values.forEach { onPlace ->
                    Text(
                        placeLabel(onPlace.first()),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = IrohacoSpacing.m).semantics { heading() },
                    )
                    onPlace.forEach { folder ->
                        val key = folder.folder.indexKey
                        val checked = key in chosen
                        ListItem(
                            leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
                            modifier = Modifier.toggleable(checked, role = Role.Checkbox) { chosen = if (it) chosen + key else chosen - key },
                        ) { Text(folder.folder.relativePath.ifEmpty { "/" }) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onChoose(chosen) }, enabled = chosen.isNotEmpty()) { Text(stringResource(R.string.settings_index_start)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_ai_cancel)) } },
    )
}

/** The device's storage, an SD card, or the account a cloud folder is on. */
@Composable
private fun placeLabel(folder: LibraryFolder): String =
    folder.accountName ?: if (folder.volumeName == PRIMARY_VOLUME) stringResource(R.string.settings_index_internal) else stringResource(R.string.settings_index_sd_card, folder.volumeName)

/** The target's folders as "place/path"; a bare path kept from before shows as it is. */
@Composable
private fun targetLabels(keys: Set<String>, folders: List<LibraryFolder>): List<String> {
    val byKey = folders.associateBy { it.folder.indexKey }
    return keys.sorted().map { key -> byKey[key]?.let { placeLabel(it) + "/" + it.folder.relativePath } ?: key.ifEmpty { "/" } }
}

private const val PRIMARY_VOLUME = "external_primary"

private fun qualityLabel(quality: VideoQuality) = when (quality) {
    VideoQuality.BALANCED -> R.string.settings_index_quality_balanced
    VideoQuality.THOROUGH -> R.string.settings_index_quality_thorough
}

private data class Target(val folders: Set<String>?)

private val ACTIVE = setOf(IndexJobState.PLANNED, IndexJobState.RUNNING, IndexJobState.PAUSING, IndexJobState.PAUSED, IndexJobState.VERIFYING)

private val previewFolders = listOf(LibraryFolder(FolderRef("v", "DCIM/Camera/"), "external_primary", false, 120))

@IrohacoPreviews
@Composable
private fun IndexingRunningPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            IndexingSettings(
                IndexingUi("j", IndexJobProgress(IndexJobState.RUNNING, 580, 400, 20, 0, frames = 300), listOf("IMG_0001.jpg"), null),
                modelReady = true, folders = previewFolders, lowCoverageVideos = 0, onStart = { _, _ -> }, onPause = {}, onResume = {}, onCancel = {}, onRetry = {},
            )
        }
    }
}

@IrohacoPreviews
@Composable
private fun IndexingPartialPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            IndexingSettings(
                IndexingUi("j", IndexJobProgress(IndexJobState.PARTIAL, 0, 998, 2, 0), listOf("IMG_0001.jpg", "IMG_0002.heic"), null),
                modelReady = true, folders = previewFolders, lowCoverageVideos = 2, onStart = { _, _ -> }, onPause = {}, onResume = {}, onCancel = {}, onRetry = {},
                pendingCount = 12, autoIndex = true,
            )
        }
    }
}

@IrohacoPreviews
@Composable
private fun IndexingNoModelPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            IndexingSettings(null, modelReady = false, folders = previewFolders, lowCoverageVideos = 0, onStart = { _, _ -> }, onPause = {}, onResume = {}, onCancel = {}, onRetry = {})
        }
    }
}
