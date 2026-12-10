package dev.irohaco.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.core.contracts.StoredAskMedia
import dev.irohaco.core.contracts.StoredAskRead
import dev.irohaco.core.contracts.StoredAskTurn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class RoomAskHistoryStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = IrohacoDatabaseFactory.open(context)
    private val store = RoomAskHistoryStore(db)

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(IrohacoDatabaseFactory.NAME)
    }

    private fun turn(question: String, at: Long, media: List<StoredAskMedia> = emptyList(), read: StoredAskRead? = null) =
        StoredAskTurn(question, showsPhotos = read != null, answerText = if (read == null) "答え" else null, answerKnown = if (read == null) true else null,
            remoteModel = null, thought = null, read = read, media = media, askedAtMs = at)

    @Test
    fun `turns come back in order with their photos, conversations by the last asked, and a deleted one is gone`() = runTest {
        val read = StoredAskRead("花火", 1, 2, MediaKind.IMAGE, true, "大阪府")
        store.append("a", "花火の写真", turn("花火の写真", 10, listOf(StoredAskMedia("x", null), StoredAskMedia("y", 7)), read))
        store.append("a", "ignored", turn("どこで見た？", 30, listOf(StoredAskMedia("x", null, "OBSERVED", 1))))
        store.append("b", "猫", turn("猫", 20))

        assertEquals(listOf("a" to "花火の写真", "b" to "猫"), store.conversations().first().map { it.id to it.title })
        val turns = store.turns("a")
        assertEquals(listOf("花火の写真", "どこで見た？"), turns.map { it.question })
        assertEquals(read, turns[0].read)
        assertEquals(listOf(StoredAskMedia("x", null), StoredAskMedia("y", 7)), turns[0].media)
        assertEquals(listOf(StoredAskMedia("x", null, "OBSERVED", 1)), turns[1].media)

        store.delete("a")
        assertEquals(emptyList(), store.turns("a"))
        assertEquals(listOf("b"), store.conversations().first().map { it.id })
    }
}
