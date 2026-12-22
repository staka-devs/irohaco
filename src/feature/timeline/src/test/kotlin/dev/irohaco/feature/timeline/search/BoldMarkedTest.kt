package dev.irohaco.feature.timeline.search

import org.junit.Test
import kotlin.test.assertEquals

class BoldMarkedTest {
    @Test
    fun showsBoldWithoutItsMarks() {
        val text = boldMarked("**函館山**で**2枚**です [1]。")
        assertEquals("函館山で2枚です [1]。", text.text)
        assertEquals(listOf(0 to 3, 4 to 6), text.spanStyles.map { it.start to it.end })
    }

    @Test
    fun leavesOtherStars() {
        listOf("2 ** 3 ** 4", "まだ**途中", "* 項目").forEach { assertEquals(it, boldMarked(it).text) }
    }
}
