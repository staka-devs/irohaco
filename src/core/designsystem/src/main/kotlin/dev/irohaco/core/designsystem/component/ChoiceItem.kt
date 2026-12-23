package dev.irohaco.core.designsystem.component

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing

/** One of several choices, the chosen one shown by its background instead of a radio button. */
@Composable
fun ChoiceItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** What the choice does takes a while: light crosses its highlight until then. */
    busy: Boolean = false,
    supportingContent: (@Composable () -> Unit)? = null,
) {
    val text = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = supportingContent,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = text),
        modifier = modifier.choice(selected, enabled, busy, onClick).alpha(if (enabled) 1f else 0.38f),
    )
}

/** The highlight and the selection of [ChoiceItem]; corners of one size, as a full circle cuts into tall items' text. */
@Composable
fun Modifier.choice(selected: Boolean, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit): Modifier =
    padding(horizontal = IrohacoSpacing.s).clip(MaterialTheme.shapes.extraLarge).choiceHighlight(selected).movingLight(busy)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)

/** The highlight of [ChoiceItem] alone, square and full width, for menu items that take the tap themselves. */
@Composable
fun Modifier.choiceHighlight(selected: Boolean): Modifier {
    val background = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    return background(background).semantics { this.selected = selected }
}
