package dev.irohaco.feature.timeline.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.feature.timeline.R

/**
 * The text read in the shown photo or video, all of it and selectable, for the user to check. A photo's can
 * be corrected ([onCorrect] with null goes back to what was read); a video's comes from many scenes, so it is
 * only shown. Nothing is shown when no text was read: a memo holds what the user wants to add.
 */
@Composable
internal fun TextSection(shown: ViewerViewModel.ShownText, onCorrect: ((String?) -> Unit)?) {
    if (shown.text == null && !shown.corrected) return
    var editing by rememberSaveable { mutableStateOf(false) }
    if (editing && onCorrect != null) {
        TextEditor(shown.text.orEmpty(), onDismiss = { editing = false }) { editing = false; onCorrect(it) }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.photo_text),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (onCorrect != null) {
                IconButton(onClick = { editing = true }) {
                    Icon(painterResource(IrohacoIcons.Edit), stringResource(R.string.details_edit, stringResource(R.string.photo_text)))
                }
            }
        }
        var all by remember(shown) { mutableStateOf(false) }
        var cut by remember(shown) { mutableStateOf(false) }
        SelectionContainer {
            Text(
                shown.text ?: stringResource(R.string.details_missing),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = if (all) Int.MAX_VALUE else FOLDED_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { cut = it.hasVisualOverflow },
            )
        }
        if (cut) TextButton(onClick = { all = true }) { Text(stringResource(R.string.photo_text_all)) }
        if (shown.corrected) {
            Text(stringResource(R.string.photo_text_corrected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onCorrect != null) TextButton(onClick = { onCorrect(null) }) { Text(stringResource(R.string.photo_text_revert)) }
        }
    }
}

/** Corrects the text; saving it empty says there is none, for marks that were read as letters. */
@Composable
private fun TextEditor(text: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.photo_text_edit)) },
        text = { OutlinedTextField(value, { value = it }, label = { Text(stringResource(R.string.photo_text)) }, minLines = 3, maxLines = 10, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onSave(value.trim()) }, enabled = value.trim() != text) { Text(stringResource(R.string.memo_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.memo_cancel)) } },
    )
}

/** Lines shown before "Show all", so a page of text does not push the details away. */
private const val FOLDED_LINES = 6

@IrohacoPreviews
@Composable
private fun TextSectionPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            Column(Modifier.padding(IrohacoSpacing.l)) {
                TextSection(ViewerViewModel.ShownText("函館山ロープウェイ\nのりば\n山麓駅\n営業時間\n10:00〜22:00\n片道\n往復", corrected = false)) {}
                TextSection(ViewerViewModel.ShownText("函館山ロープウェイ のりば", corrected = true)) {}
            }
        }
    }
}
