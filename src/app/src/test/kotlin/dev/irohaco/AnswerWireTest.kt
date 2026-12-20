package dev.irohaco

import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolResult
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A tool conversation crosses into the answer process and comes back as it was. */
@RunWith(RobolectricTestRunner::class)
class AnswerWireTest {
    @Test
    fun `messages, calls with lists and images in their results come back the same`() {
        val call = ToolCall("c0", "look_at", mapOf("numbers" to listOf(1, 2), "words" to "海", "none" to null))
        val sent = listOf(
            AgentMessage.Question("Q"),
            AgentMessage.Reply("", listOf(call), ""),
            AgentMessage.Results(listOf(ToolResult("c0", "look_at", "two photos", listOf(byteArrayOf(1), byteArrayOf(2, 3))))),
        )
        val images = listOf(byteArrayOf(1), byteArrayOf(2, 3))
        val back = Wire.messages(Wire.messages(sent), images)

        assertEquals(sent.take(2), back.take(2))
        val results = (back[2] as AgentMessage.Results).results.single()
        assertEquals("two photos", results.text)
        assertEquals(listOf(listOf<Byte>(1), listOf<Byte>(2, 3)), results.images.map { it.toList() })
        assertEquals(sent[1], Wire.reply(Wire.reply(sent[1] as AgentMessage.Reply)))
    }
}
