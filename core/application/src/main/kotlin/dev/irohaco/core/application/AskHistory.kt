package dev.irohaco.core.application

import dev.irohaco.core.contracts.AskConversation
import dev.irohaco.core.contracts.AskHistoryStore
import dev.irohaco.core.contracts.MediaItems
import dev.irohaco.core.contracts.StoredAskMedia
import dev.irohaco.core.contracts.StoredAskRead
import dev.irohaco.core.contracts.StoredAskTurn
import kotlinx.coroutines.flow.Flow

/**
 * Keeps the conversations with the AI about the library, so the user can open one again and ask on (#302). A turn is
 * kept once it has an answer or the photos it asked for; one that failed is asked again rather than kept.
 */
class AskHistory(
    private val store: AskHistoryStore,
    private val items: MediaItems,
    private val newId: () -> String,
    private val now: () -> Long,
) {
    /** A kept turn: the photos it asked for ([found]) or the [answer], with the search it was read as. */
    data class Turn(val question: String, val read: ReadQuery?, val found: ChatWithLibrary.Found?, val answer: AskResult.Answered?)

    fun conversations(): Flow<List<AskConversation>> = store.conversations()

    fun newConversationId(): String = newId()

    suspend fun keep(conversationId: String, turn: Turn) {
        val read = (turn.found?.read ?: turn.read)?.let { StoredAskRead(it.rest, it.fromMs, it.untilMs, it.kind, it.hasWords, it.place) }
        val media = turn.found?.hits?.map { StoredAskMedia(it.item.assetId, it.timestampMs) }
            ?: turn.answer?.citations.orEmpty().map { StoredAskMedia(it.hit.item.assetId, it.hit.timestampMs, it.basis.name, it.number) }
        store.append(
            conversationId,
            title = store.turns(conversationId).firstOrNull()?.question ?: turn.question,
            turn = StoredAskTurn(
                question = turn.question,
                showsPhotos = turn.found != null,
                answerText = turn.answer?.text,
                answerKnown = turn.answer?.known,
                remoteModel = turn.answer?.remoteModel,
                thought = turn.answer?.thought?.ifEmpty { null },
                read = read,
                media = media,
                askedAtMs = now(),
            ),
        )
    }

    /** The turns of [conversationId]; photos no longer in the library are left out. */
    suspend fun open(conversationId: String): List<Turn> {
        val stored = store.turns(conversationId)
        val present = items.items(stored.flatMap { t -> t.media.map { it.assetId } }.distinct(), emptySet(), favoritesOnly = false).associateBy { it.assetId }
        return stored.map { t ->
            val read = t.read?.let { ReadQuery(it.rest, it.fromMs, it.untilMs, it.kind, it.hasWords, it.place) }
            val hits = t.media.mapNotNull { m -> present[m.assetId]?.let { m to SearchHit(it, m.timestampMs, emptySet(), null) } }
            if (t.showsPhotos) {
                Turn(t.question, read, ChatWithLibrary.Found(read ?: ReadQuery(t.question), hits.map { it.second }), null)
            } else {
                val citations = hits.map { (m, hit) -> Citation(hit, m.basis?.let(Basis::valueOf) ?: Basis.OBSERVED, m.number ?: 0) }
                Turn(t.question, read, null, AskResult.Answered(t.answerText.orEmpty(), t.answerKnown ?: true, citations, t.remoteModel, t.thought.orEmpty()))
            }
        }
    }

    suspend fun delete(conversationId: String) = store.delete(conversationId)
}
