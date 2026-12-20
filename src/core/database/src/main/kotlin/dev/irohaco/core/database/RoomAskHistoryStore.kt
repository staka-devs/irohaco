package dev.irohaco.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import dev.irohaco.core.contracts.AskConversation
import dev.irohaco.core.contracts.AskHistoryStore
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.core.contracts.StoredAskMedia
import dev.irohaco.core.contracts.StoredAskRead
import dev.irohaco.core.contracts.StoredAskTurn
import kotlinx.coroutines.flow.Flow

@Dao
interface AskHistoryDao {
    @Query("SELECT conversation_id AS id, title, updated_at AS updatedAtMs FROM ask_conversations ORDER BY updated_at DESC")
    fun conversations(): Flow<List<AskConversation>>

    @Query("SELECT * FROM ask_turns WHERE conversation_id = :conversationId ORDER BY position")
    suspend fun turns(conversationId: String): List<AskTurnsEntity>

    @Query("SELECT * FROM ask_turn_media WHERE conversation_id = :conversationId ORDER BY position, ordinal")
    suspend fun media(conversationId: String): List<AskTurnMediaEntity>

    @Query("INSERT OR IGNORE INTO ask_conversations(conversation_id, title, created_at, updated_at) VALUES (:id, :title, :now, :now)")
    suspend fun insertConversation(id: String, title: String, now: Long)

    @Query("UPDATE ask_conversations SET updated_at = :now WHERE conversation_id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM ask_turns WHERE conversation_id = :id")
    suspend fun nextPosition(id: String): Long

    @androidx.room.Insert
    suspend fun insertTurn(turn: AskTurnsEntity)

    @androidx.room.Insert
    suspend fun insertMedia(media: List<AskTurnMediaEntity>)

    @Query("DELETE FROM ask_conversations WHERE conversation_id = :id")
    suspend fun delete(id: String)

    @Transaction
    suspend fun append(id: String, title: String, turn: StoredAskTurn) {
        insertConversation(id, title, turn.askedAtMs)
        touch(id, turn.askedAtMs)
        val position = nextPosition(id)
        val read = turn.read
        insertTurn(
            AskTurnsEntity(
                conversationId = id, position = position, question = turn.question, showsPhotos = if (turn.showsPhotos) 1 else 0,
                answerText = turn.answerText, answerKnown = turn.answerKnown?.let { if (it) 1L else 0L }, remoteModel = turn.remoteModel,
                thought = turn.thought, readRest = read?.rest, readFrom = read?.fromMs, readUntil = read?.untilMs, readKind = read?.kind?.name,
                readHasWords = read?.let { if (it.hasWords) 1L else 0L }, readPlace = read?.place, askedAt = turn.askedAtMs,
            ),
        )
        insertMedia(
            turn.media.mapIndexed { i, m ->
                AskTurnMediaEntity(id, position, i.toLong(), m.assetId, m.timestampMs, m.basis, m.number?.toLong())
            },
        )
    }
}

class RoomAskHistoryStore(private val db: IrohacoDatabase) : AskHistoryStore {
    private val dao get() = db.askHistoryDao()

    override fun conversations() = dao.conversations()

    override suspend fun turns(conversationId: String): List<StoredAskTurn> {
        val media = dao.media(conversationId).groupBy { it.position }
        return dao.turns(conversationId).map { t ->
            StoredAskTurn(
                question = t.question,
                showsPhotos = t.showsPhotos == 1L,
                answerText = t.answerText,
                answerKnown = t.answerKnown?.let { it == 1L },
                remoteModel = t.remoteModel,
                thought = t.thought,
                read = t.readRest?.let { rest ->
                    StoredAskRead(rest, t.readFrom, t.readUntil, t.readKind?.let(MediaKind::valueOf), t.readHasWords == 1L, t.readPlace)
                },
                media = media[t.position].orEmpty().map { StoredAskMedia(it.assetId, it.timestampMs, it.basis, it.citationNumber?.toInt()) },
                askedAtMs = t.askedAt,
            )
        }
    }

    override suspend fun append(conversationId: String, title: String, turn: StoredAskTurn) = dao.append(conversationId, title, turn)

    override suspend fun delete(conversationId: String) = dao.delete(conversationId)
}
