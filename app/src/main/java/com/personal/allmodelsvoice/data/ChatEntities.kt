package com.personal.allmodelsvoice.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.personal.allmodelsvoice.network.AllModelsDefaults
import com.personal.allmodelsvoice.network.ChatRequestConfig
import com.personal.allmodelsvoice.network.RoutingPreset

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String = "New Chat",
    val systemPrompt: String = AllModelsDefaults.DEFAULT_SYSTEM_PROMPT,
    val model: String = AllModelsDefaults.DEFAULT_MODEL,
    val routingPreset: String = RoutingPreset.FAST_ZDR.name,
    val customProviderOrder: String = AllModelsDefaults.DEFAULT_PROVIDER_ORDER,
    val zdrOnly: Boolean = true,
    val allowFallbacks: Boolean = true,
    val reasoningEffort: String = AllModelsDefaults.DEFAULT_REASONING_EFFORT,
    val temperature: Float = AllModelsDefaults.DEFAULT_TEMPERATURE,
    val maxContextMessages: Int = AllModelsDefaults.DEFAULT_MAX_CONTEXT_MESSAGES,
    val speechRate: Float = AllModelsDefaults.DEFAULT_SPEECH_RATE,
    val handsFreeLoop: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun toRequestConfig(): ChatRequestConfig = ChatRequestConfig(
        model = model,
        systemPrompt = systemPrompt,
        routingPreset = RoutingPreset.fromName(routingPreset),
        customProviderOrder = customProviderOrder,
        zdrOnly = zdrOnly,
        allowFallbacks = allowFallbacks,
        reasoningEffort = reasoningEffort,
        temperature = temperature,
        maxContextMessages = maxContextMessages
    )
}

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["chatId", "createdAt"])]
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val chatId: Long,
    val role: String, // "user" or "assistant"
    val content: String,
    val provider: String? = null,
    val ttftMs: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class ChatSessionSummary(
    val id: Long,
    val title: String,
    val model: String,
    val routingPreset: String,
    val updatedAt: Long,
    val messageCount: Int,
    val lastMessagePreview: String?
)
