package com.personal.allmodelsvoice.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {

    @Query(
        """
        SELECT s.id, s.title, s.model, s.routingPreset, s.updatedAt,
               COUNT(m.id) AS messageCount,
               (SELECT m2.content FROM chat_messages m2
                WHERE m2.chatId = s.id
                ORDER BY m2.createdAt DESC, m2.id DESC LIMIT 1) AS lastMessagePreview
        FROM chat_sessions s
        LEFT JOIN chat_messages m ON m.chatId = s.id
        GROUP BY s.id
        ORDER BY s.updatedAt DESC, s.id DESC
        """
    )
    fun observeChatSummaries(): Flow<List<ChatSessionSummary>>

    @Query("SELECT * FROM chat_sessions WHERE id = :chatId LIMIT 1")
    fun observeSession(chatId: Long): Flow<ChatSessionEntity?>

    @Query("SELECT * FROM chat_sessions WHERE id = :chatId LIMIT 1")
    suspend fun getSession(chatId: Long): ChatSessionEntity?

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun getMostRecentSession(): ChatSessionEntity?

    @Query(
        """
        SELECT s.* FROM chat_sessions s
        LEFT JOIN chat_messages m ON m.chatId = s.id
        GROUP BY s.id
        HAVING COUNT(m.id) = 0
        ORDER BY s.updatedAt DESC, s.id DESC
        LIMIT 1
        """
    )
    suspend fun getMostRecentEmptySession(): ChatSessionEntity?

    @Query("SELECT COUNT(*) FROM chat_messages WHERE chatId = :chatId")
    suspend fun getMessageCount(chatId: Long): Int

    @Insert
    suspend fun insertSession(session: ChatSessionEntity): Long

    @Update
    suspend fun updateSession(session: ChatSessionEntity)

    @Query("UPDATE chat_sessions SET updatedAt = :timestamp WHERE id = :chatId")
    suspend fun touchSession(chatId: Long, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE chat_sessions SET title = :title, updatedAt = :timestamp WHERE id = :chatId")
    suspend fun updateSessionTitle(chatId: Long, title: String, timestamp: Long = System.currentTimeMillis())

    @Query("DELETE FROM chat_sessions WHERE id = :chatId")
    suspend fun deleteSession(chatId: Long)

    @Query("SELECT * FROM chat_messages WHERE chatId = :chatId ORDER BY createdAt ASC, id ASC")
    fun observeMessages(chatId: Long): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE chatId = :chatId ORDER BY createdAt ASC, id ASC")
    suspend fun getMessages(chatId: Long): List<ChatMessageEntity>

    @Insert
    suspend fun insertMessage(message: ChatMessageEntity): Long

    @Query("DELETE FROM chat_messages WHERE chatId = :chatId")
    suspend fun clearMessages(chatId: Long)
}
