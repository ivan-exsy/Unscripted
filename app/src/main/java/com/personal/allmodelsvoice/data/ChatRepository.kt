package com.personal.allmodelsvoice.data

import kotlinx.coroutines.flow.Flow

class ChatRepository(
    private val dao: ChatDao,
    private val settingsStore: GlobalSettingsStore
) {
    fun observeChatSummaries(): Flow<List<ChatSessionSummary>> = dao.observeChatSummaries()

    fun observeSession(chatId: Long): Flow<ChatSessionEntity?> = dao.observeSession(chatId)

    fun observeMessages(chatId: Long): Flow<List<ChatMessageEntity>> = dao.observeMessages(chatId)

    suspend fun getOrCreateInitialChat(): Long {
        val savedId = settingsStore.getLastActiveChatId()
        if (savedId > 0L && dao.getSession(savedId) != null) {
            return savedId
        }
        val mostRecent = dao.getMostRecentSession()
        if (mostRecent != null) {
            settingsStore.setLastActiveChatId(mostRecent.id)
            return mostRecent.id
        }
        return createChat(settingsStore.settings.value.toNewChatSession())
    }

    suspend fun createChat(session: ChatSessionEntity): Long {
        val now = System.currentTimeMillis()
        val id = dao.insertSession(session.copy(id = 0L, createdAt = now, updatedAt = now))
        settingsStore.setLastActiveChatId(id)
        return id
    }

    suspend fun updateChatSettings(session: ChatSessionEntity) {
        dao.updateSession(session.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteChat(chatId: Long): Long {
        dao.deleteSession(chatId)
        val fallback = dao.getMostRecentSession()
        return if (fallback != null) {
            settingsStore.setLastActiveChatId(fallback.id)
            fallback.id
        } else {
            createChat(settingsStore.settings.value.toNewChatSession())
        }
    }

    suspend fun clearChatMessages(chatId: Long) {
        dao.clearMessages(chatId)
        dao.touchSession(chatId)
    }

    suspend fun getMessageCount(chatId: Long): Int = dao.getMessageCount(chatId)

    /**
     * Switches to a clean empty thread refreshed with current global defaults
     * (including the latest saved default system prompt), reusing an existing empty
     * thread if one already exists to avoid empty thread clutter.
     */
    suspend fun openOrReuseFreshEmptyChat(): Long {
        val freshDefaults = settingsStore.settings.value.toNewChatSession()
        val existingEmpty = dao.getMostRecentEmptySession()
        return if (existingEmpty != null) {
            val refreshed = freshDefaults.copy(
                id = existingEmpty.id,
                createdAt = existingEmpty.createdAt,
                updatedAt = System.currentTimeMillis()
            )
            dao.updateSession(refreshed)
            settingsStore.setLastActiveChatId(existingEmpty.id)
            existingEmpty.id
        } else {
            createChat(freshDefaults)
        }
    }

    suspend fun getMessages(chatId: Long): List<ChatMessageEntity> = dao.getMessages(chatId)

    suspend fun addUserMessage(chatId: Long, content: String): Long {
        val now = System.currentTimeMillis()
        val id = dao.insertMessage(
            ChatMessageEntity(
                chatId = chatId,
                role = "user",
                content = content,
                createdAt = now
            )
        )
        val session = dao.getSession(chatId)
        if (session != null && session.title == "New Chat") {
            val autoTitle = content
                .trim()
                .replace(Regex("\\s+"), " ")
                .take(42)
                .let { if (content.trim().length > 42) "$it..." else it }
                .ifBlank { "New Chat" }
            dao.updateSessionTitle(chatId, autoTitle, now)
        } else {
            dao.touchSession(chatId, now)
        }
        return id
    }

    suspend fun addAssistantMessage(
        chatId: Long,
        content: String,
        provider: String?,
        ttftMs: Long?
    ): Long {
        val now = System.currentTimeMillis()
        val id = dao.insertMessage(
            ChatMessageEntity(
                chatId = chatId,
                role = "assistant",
                content = content,
                provider = provider,
                ttftMs = ttftMs,
                createdAt = now
            )
        )
        dao.touchSession(chatId, now)
        return id
    }
}
