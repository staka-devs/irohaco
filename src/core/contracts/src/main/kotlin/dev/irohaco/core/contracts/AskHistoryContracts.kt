package dev.irohaco.core.contracts

import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.flow.Flow

/** A conversation with the AI about the library (#302); [title] is its first question. */
data class AskConversation(val id: String, val title: String, val updatedAtMs: Long)

/** The search a question was read as, as stored. */
data class StoredAskRead(
    val rest: String,
    val fromMs: Long?,
    val untilMs: Long?,
    val kind: MediaKind?,
    val hasWords: Boolean,
    val place: String?,
)

/** A photo or a video's scene a turn showed or cited; [basis] and [number] are set for a citation. */
data class StoredAskMedia(val assetId: String, val timestampMs: Long?, val basis: String? = null, val number: Int? = null)

/** One question and its answer, or the photos it asked to see ([showsPhotos]). */
data class StoredAskTurn(
    val question: String,
    val showsPhotos: Boolean,
    val answerText: String?,
    val answerKnown: Boolean?,
    val remoteModel: String?,
    val thought: String?,
    val read: StoredAskRead?,
    val media: List<StoredAskMedia>,
    val askedAtMs: Long,
)

interface AskHistoryStore {
    /** Every conversation, the last asked in first. */
    fun conversations(): Flow<List<AskConversation>>

    /** The turns of [conversationId] in order; empty when it is gone. */
    suspend fun turns(conversationId: String): List<StoredAskTurn>

    /** Adds [turn] as the next of [conversationId], making the conversation with [title] when it is new. */
    suspend fun append(conversationId: String, title: String, turn: StoredAskTurn)

    suspend fun delete(conversationId: String)
}
