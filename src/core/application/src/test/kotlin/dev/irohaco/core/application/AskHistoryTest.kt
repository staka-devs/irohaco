package dev.irohaco.core.application

import dev.irohaco.core.contracts.AskConversation
import dev.irohaco.core.contracts.AskHistoryStore
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.core.contracts.StoredAskTurn
import dev.irohaco.core.contracts.TimelineItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class AskHistoryTest {
    private class Store : AskHistoryStore {
        val turns = mutableMapOf<String, MutableList<StoredAskTurn>>()
        val titles = mutableMapOf<String, String>()
        override fun conversations() = MutableStateFlow(titles.map { (id, title) -> AskConversation(id, title, 0) })
        override suspend fun turns(conversationId: String) = turns[conversationId].orEmpty()
        override suspend fun append(conversationId: String, title: String, turn: StoredAskTurn) {
            titles[conversationId] = title
            turns.getOrPut(conversationId) { mutableListOf() } += turn
        }
        override suspend fun delete(conversationId: String) {
            turns -= conversationId
            titles -= conversationId
        }
    }

    private fun item(id: String) = TimelineItem(id, MediaKind.IMAGE, "content://$id", 0)

    private val store = Store()
    // "b" is gone from the library.
    private val history = AskHistory(store, { ids, _, _ -> ids.filter { it != "b" }.map(::item) }, { "c1" }, { 5 })

    @Test
    fun `an answer and a request for photos come back as they were asked, without photos that are gone`() = runTest {
        val read = ReadQuery("花火", fromMs = 1, untilMs = 2, kind = MediaKind.IMAGE, place = "大阪府")
        val found = ChatWithLibrary.Found(read, listOf(SearchHit(item("a"), null, emptySet(), null), SearchHit(item("b"), null, emptySet(), null)))
        history.keep("c1", AskHistory.Turn("花火の写真", read, found, null))
        val answer = AskResult.Answered("大阪で見ました [1]", known = true, citations = listOf(Citation(SearchHit(item("a"), 40, emptySet(), null), Basis.OBSERVED, 1)), remoteModel = "Claude")
        history.keep("c1", AskHistory.Turn("どこで見た？", read, null, answer))

        val turns = history.open("c1")

        assertEquals("花火の写真", store.titles["c1"])
        assertEquals(listOf("a"), turns[0].found?.hits?.map { it.item.assetId })
        assertEquals(read, turns[0].found?.read)
        assertEquals("大阪で見ました [1]", turns[1].answer?.text)
        assertEquals(listOf(Triple("a", 40L, 1)), turns[1].answer?.citations?.map { Triple(it.hit.item.assetId, it.hit.timestampMs, it.number) })
        assertEquals("Claude", turns[1].answer?.remoteModel)
    }
}
