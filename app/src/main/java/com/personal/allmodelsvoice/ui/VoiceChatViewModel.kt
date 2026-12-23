package com.personal.allmodelsvoice.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.personal.allmodelsvoice.VoiceChatApp
import com.personal.allmodelsvoice.data.ChatMessageEntity
import com.personal.allmodelsvoice.data.ChatSessionEntity
import com.personal.allmodelsvoice.data.ChatSessionSummary
import com.personal.allmodelsvoice.data.GlobalSettings
import com.personal.allmodelsvoice.network.CatalogModel
import com.personal.allmodelsvoice.network.CreditsData
import com.personal.allmodelsvoice.voice.TtsVoiceOption
import kotlinx.coroutines.flow.StateFlow

enum class VoicePhase {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val backgroundSessionActive: Boolean = false,
    val partialTranscript: String = "",
    val streamingAssistantText: String = "",
    val streamingProvider: String? = null,
    val rmsLevel: Float = 0f,
    val errorMessage: String? = null,
    val credits: CreditsData? = null,
    val isCheckingCredits: Boolean = false,
    val creditsError: String? = null,
    val availableModels: List<CatalogModel> = emptyList(),
    val isLoadingModels: Boolean = false,
    val modelsError: String? = null,
    val activeTtsEngine: String = "System TTS",
    val availableVoices: List<TtsVoiceOption> = emptyList()
)

class VoiceChatViewModel(application: Application) : AndroidViewModel(application) {
    private val controller = (application as VoiceChatApp).voiceController

    val globalSettings: StateFlow<GlobalSettings> = controller.globalSettings
    val activeChatId: StateFlow<Long> = controller.activeChatId
    val chatSummaries: StateFlow<List<ChatSessionSummary>> = controller.chatSummaries
    val activeSession: StateFlow<ChatSessionEntity?> = controller.activeSession
    val messages: StateFlow<List<ChatMessageEntity>> = controller.messages
    val uiState: StateFlow<VoiceUiState> = controller.uiState

    fun refreshVoices() = controller.refreshVoices()
    fun previewVoice(voiceName: String, rate: Float? = null, pitch: Float? = null) =
        controller.previewVoice(voiceName, rate, pitch)
    fun selectVoice(voiceName: String) = controller.selectVoice(voiceName)

    fun loadAvailableModels(forceRefresh: Boolean = false) = controller.loadAvailableModels(forceRefresh)
    fun applyModelSelection(modelId: String, applyToCurrentChat: Boolean, setAsDefault: Boolean) =
        controller.applyModelSelection(modelId, applyToCurrentChat, setAsDefault)

    fun selectChat(chatId: Long) = controller.selectChat(chatId)
    fun startNewChat(customSession: ChatSessionEntity? = null) = controller.startNewChat(customSession)
    fun closeCurrentChat(onAlreadyEmpty: () -> Unit) = controller.closeCurrentChat(onAlreadyEmpty)
    fun updateActiveChatSettings(updated: ChatSessionEntity) = controller.updateActiveChatSettings(updated)
    fun toggleHandsFreeForActiveChat() = controller.toggleHandsFreeForActiveChat()
    fun deleteChat(chatId: Long) = controller.deleteChat(chatId)
    fun clearActiveChatHistory() = controller.clearActiveChatHistory()
    fun saveGlobalSettings(updated: GlobalSettings) = controller.saveGlobalSettings(updated)
    suspend fun verifyAndSaveApiKey(rawKey: String) = controller.verifyAndSaveApiKey(rawKey)
    suspend fun testModelRoute(rawKey: String) = controller.testModelRoute(rawKey)
    fun clearApiKey() = controller.clearApiKey()
    fun refreshCredits() = controller.refreshCredits()

    fun startBackgroundSession(startListeningImmediately: Boolean = false) =
        controller.startBackgroundSession(startListeningImmediately)
    fun stopBackgroundSession() = controller.stopBackgroundSession()
    fun setBackgroundHandsFreePreference(enabled: Boolean) =
        controller.setBackgroundHandsFreePreference(enabled)

    fun onMicButtonTapped() = controller.onMicButtonTapped(calledFromForegroundUi = true)
    fun stopAllAudioAndStreams() = controller.stopAllAudioAndStreams()
    fun speakMessage(text: String) = controller.speakMessage(text)
    fun reportDiagnosticError(message: String) = controller.reportDiagnosticError(message)
    fun clearError() = controller.clearError()
    fun sendTextMessage(text: String) = controller.sendTextMessage(text)
}
