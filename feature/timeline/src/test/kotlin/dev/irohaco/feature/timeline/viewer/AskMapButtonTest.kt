package dev.irohaco.feature.timeline.viewer

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.irohaco.core.application.AskResult
import dev.irohaco.core.application.ReadQuery
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.feature.timeline.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/** An answer to a question that names a period offers that period on the map; one without a period does not. */
@RunWith(RobolectricTestRunner::class)
class AskMapButtonTest {
    @get:Rule val rule = createComposeRule()

    private fun show(read: ReadQuery, onShowMap: (Long, Long) -> Unit) = rule.setContent {
        IrohacoTheme(dynamicColor = false) {
            AskContent(
                turns = listOf(AskTurn("Where did I go last summer?", AskResult.Answered("Kyoto.", true, emptyList()), answering = false, read = read)),
                hint = "",
                onAsk = {},
                onOpen = {},
                onOpenSettings = {},
                askingLabel = R.string.search_asking,
                caution = R.string.search_ask_caution,
                onShowMap = onShowMap,
            )
        }
    }

    @Test
    fun `a period opens on the map`() {
        var shown: Pair<Long, Long>? = null
        show(ReadQuery("", fromMs = 10, untilMs = 20)) { from, until -> shown = from to until }
        rule.onNodeWithText("Show on the map").performClick()
        assertEquals(10L to 20L, shown)
    }

    @Test
    fun `no period, no map`() {
        show(ReadQuery("kyoto")) { _, _ -> }
        rule.onAllNodesWithText("Show on the map").assertCountEquals(0)
    }
}
