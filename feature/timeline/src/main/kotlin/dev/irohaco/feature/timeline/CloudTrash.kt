package dev.irohaco.feature.timeline

import android.content.res.Resources
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.irohaco.core.application.CloudUri
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.TimelineItem
import kotlinx.coroutines.CancellationException

/** A cloud photo (ADR-0035): the system's dialogs to change or trash a file take only the device's own. */
internal fun TimelineItem.inCloud() = contentUri.startsWith("${CloudUri.SCHEME}://")

/** How moving cloud photos to their services' trash went, for the Snackbar. */
data class CloudTrashed(val count: Int, val done: Boolean)

/** Moves the cloud photos to their services' trash; any failure, such as a token without the write scope, is reported, not thrown. */
internal suspend fun trashInCloud(trash: suspend (List<String>) -> Unit, items: List<TimelineItem>): CloudTrashed {
    val done = try {
        trash(items.map { it.contentUri })
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
    return CloudTrashed(items.size, done)
}

internal fun CloudTrashed.message(resources: Resources): String =
    if (done) resources.getQuantityString(R.plurals.timeline_trashed, count, count) else resources.getString(R.string.timeline_cloud_trash_failed)

/** No system dialog asks before a cloud photo goes, so this one does, naming the services whose trash keeps them. */
@Composable
internal fun CloudTrashDialog(items: List<TimelineItem>, accounts: List<CloudAccount>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val cloud = items.filter { it.inCloud() }
    val volumes = cloud.mapNotNull { CloudUri.parse(it.contentUri)?.first }.toSet()
    val services = accounts.filter { it.volumeId in volumes }.map { it.service }.distinct().map { stringResource(it.label()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.timeline_cloud_trash_confirm, cloud.size, cloud.size)) },
        text = { Text(stringResource(R.string.timeline_cloud_trash_note, services.joinToString(" / "))) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.timeline_cloud_trash_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.timeline_cancel)) } },
    )
}
