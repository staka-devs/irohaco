package dev.irohaco.feature.timeline.search

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Test
import kotlin.test.assertEquals

/** The matched text under a search result marks the searched words. */
class HighlightedTest {
    private val mark = SpanStyle(fontWeight = FontWeight.Bold)

    @Test
    fun marksEveryWordWithoutCase() {
        val text = highlighted("Tokyo tower, TOKYO bay", listOf("tokyo", "bay"), mark)
        assertEquals("Tokyo tower, TOKYO bay", text.text)
        assertEquals(listOf(0 to 5, 13 to 18, 19 to 22), text.spanStyles.map { it.start to it.end }.sortedBy { it.first })
    }

    @Test
    fun cutsTheStartWhenTheMatchIsFar() {
        val text = highlighted("あ".repeat(30) + "海", listOf("海"), mark)
        assertEquals("…" + "あ".repeat(8) + "海", text.text)
        assertEquals(listOf(9 to 10), text.spanStyles.map { it.start to it.end })
    }

    @Test
    fun joinsLines() {
        assertEquals("GMO 8.7", highlighted("GMO\n8.7", listOf("gmo"), mark).text)
    }

    @Test
    fun leavesTextWithoutMatchAsIs() {
        assertEquals(0, highlighted("看板", listOf("うみ"), mark).spanStyles.size)
    }
}
