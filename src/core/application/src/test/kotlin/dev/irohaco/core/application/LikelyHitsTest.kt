package dev.irohaco.core.application

import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.domain.MediaKind
import org.junit.Test
import kotlin.test.assertEquals

class LikelyHitsTest {
    private fun hit(id: String, similarity: Float?, vararg evidence: Evidence) =
        SearchHit(TimelineItem(id, MediaKind.IMAGE, "content://$id", 0), null, evidence.toSet(), null, similarities = similarity?.let { mapOf("s" to it) }.orEmpty())

    @Test
    fun `of the files found by meaning only those about as close as the closest stay`() {
        val hits = listOf(
            hit("ramen", 0.71f, Evidence.MEANING), hit("food", 0.68f, Evidence.MEANING), hit("street", 0.62f, Evidence.MEANING),
            hit("menu", null, Evidence.TEXT), hit("noted", 0.55f, Evidence.MEANING, Evidence.MEMO),
        )
        assertEquals(listOf("ramen", "food", "menu", "noted"), LibraryTools.likely(hits).map { it.item.assetId })
        assertEquals(emptyList(), LibraryTools.likely(emptyList()))
    }
}
