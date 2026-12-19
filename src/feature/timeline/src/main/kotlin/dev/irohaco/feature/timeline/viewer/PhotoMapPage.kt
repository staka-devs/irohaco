package dev.irohaco.feature.timeline.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.irohaco.core.contracts.LocatedAsset
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.library.MapLibreClusterMap

/** The photo on the app's map (PRD GAL-013), its thumbnail at its place; the menu changes the place or opens another map app. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhotoMapPage(
    item: TimelineItem,
    point: GeoPoint,
    title: String?,
    onBack: () -> Unit,
    onMove: () -> Unit,
    onOtherApp: () -> Unit,
) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title ?: stringResource(R.string.map_title)) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.viewer_back)) } },
                    actions = {
                        Box {
                            var menu by remember { mutableStateOf(false) }
                            IconButton(onClick = { menu = true }) { Icon(painterResource(IrohacoIcons.MoreVert), stringResource(R.string.timeline_more)) }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_map_move)) },
                                    leadingIcon = { Icon(painterResource(IrohacoIcons.Edit), contentDescription = null) },
                                    onClick = { menu = false; onMove() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_map_other_app)) },
                                    leadingIcon = { Icon(painterResource(IrohacoIcons.Map), contentDescription = null) },
                                    onClick = { menu = false; onOtherApp() },
                                )
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                MapLibreClusterMap(listOf(LocatedAsset(item.assetId, point, item.contentUri)), onOpenArea = null, center = point)
            }
        }
    }
}
