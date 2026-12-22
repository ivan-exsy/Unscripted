package com.personal.allmodelsvoice.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.personal.allmodelsvoice.VoiceChatApp
import com.personal.allmodelsvoice.data.ChatMessageEntity
import com.personal.allmodelsvoice.data.ChatSessionEntity
import com.personal.allmodelsvoice.data.ChatSessionSummary
import com.personal.allmodelsvoice.data.GlobalSettings
import com.personal.allmodelsvoice.network.ApiMessage
import com.personal.allmodelsvoice.network.CatalogModel
import com.personal.allmodelsvoice.network.CreditsData
import com.personal.allmodelsvoice.network.StreamEvent
import com.personal.allmodelsvoice.voice.AndroidSpeechInputManager
import com.personal.allmodelsvoice.voice.SentenceChunker
import com.personal.allmodelsvoice.voice.StreamingTtsManager
import com.personal.allmodelsvoice.voice.TtsVoiceOption
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VoicePhase {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.IDLE,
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

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceChatViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as VoiceChatApp
    private val repository = app.chatRepository
    private val settingsStore = app.settingsStore
    private val apiClient = app.apiClient

    val globalSettings: StateFlow<GlobalSettings> = settingsStore.settings

    private val _activeChatId = MutableStateFlow(-1L)
    val activeChatId: StateFlow<Long> = _activeChatId.asStateFlow()

    val chatSummaries: StateFlow<List<ChatSessionSummary>> = repository
        .observeChatSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeSession: StateFlow<ChatSessionEntity?> = _activeChatId
        .flatMapLatest { id -> if (id > 0L) repository.observeSession(id) else flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val messages: StateFlow<List<ChatMessageEntity>> = _activeChatId
        .flatMapLatest { id -> if (id > 0L) repository.observeMessages(id) else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _uiState = MutableStateFlow(VoiceUiState())
    val uiState: StateFlow<VoiceUiState> = _uiState.asStateFlow()

    private var streamJob: Job? = null
    private var autoResumeJob: Job? = null
    private var lastTurnWasVoice: Boolean = false

    private val ttsManager = StreamingTtsManager(
        context = application,
        onSpeakingStateChanged = { speaking ->
            _uiState.update { state ->
                if (speaking && state.phase != VoicePhase.LISTENING) {
                    state.copy(phase = VoicePhase.SPEAKING)
                } else {
                    state
                }
            }
        },
        onAllSpeechFinished = {
            handleAllSpeechFinished()
        },
        onEngineReady = {
            syncTtsPreferences()
            refreshVoices()
        }
    )

    private val speechManager = AndroidSpeechInputManager(
        context = application,
        onListeningChanged = { listening ->
            _uiState.update { state ->
                if (listening) {
                    state.copy(phase = VoicePhase.LISTENING, errorMessage = null)
                } else if (state.phase == VoicePhase.LISTENING) {
                    state.copy(phase = VoicePhase.IDLE, partialTranscript = "")
                } else {
                    state
                }
            }
        },
        onRmsChanged = { rms ->
            _uiState.update { it.copy(rmsLevel = rms) }
        },
        onPartialTranscript = { partial ->
            _uiState.update { it.copy(partialTranscript = partial) }
        },
        onFinalTranscript = { transcript ->
            _uiState.update { it.copy(partialTranscript = "") }
            sendUserTurn(transcript, fromVoice = true)
        },
        onError = { message, isRecoverableSilence ->
            _uiState.update { state ->
                state.copy(
                    phase = VoicePhase.IDLE,
                    partialTranscript = "",
                    errorMessage = if (isRecoverableSilence) null else message
                )
            }
        }
    )

    init {
        viewModelScope.launch {
            val initialId = repository.getOrCreateInitialChat()
            _activeChatId.value = initialId
        }
        syncTtsPreferences()
    }

    private fun syncTtsPreferences() {
        val current = globalSettings.value
        ttsManager.setVoiceName(current.ttsVoiceName)
        ttsManager.setPitch(current.ttsPitch)
        ttsManager.setSpeechRate(activeSession.value?.speechRate ?: current.defaultSpeechRate)
    }

    fun refreshVoices() {
        _uiState.update {
            it.copy(
                activeTtsEngine = ttsManager.getActiveEngineName(),
                availableVoices = ttsManager.getAvailableVoices()
            )
        }
    }

    fun previewVoice(voiceName: String, rate: Float? = null, pitch: Float? = null) {
        val g = globalSettings.value
        ttsManager.previewVoice(
            voiceName = voiceName,
            rate = rate ?: activeSession.value?.speechRate ?: g.defaultSpeechRate,
            pitch = pitch ?: g.ttsPitch
        )
    }

    fun selectVoice(voiceName: String) {
        val updated = globalSettings.value.copy(ttsVoiceName = voiceName.trim())
        settingsStore.updateSettings(updated)
        ttsManager.setVoiceName(voiceName.trim())
    }

    fun loadAvailableModels(forceRefresh: Boolean = false) {
        if (!forceRefresh && _uiState.value.availableModels.isNotEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingModels = true, modelsError = null) }
            apiClient.fetchAvailableModels()
                .onSuccess { list ->
                    _uiState.update {
                        it.copy(
                            availableModels = list,
                            isLoadingModels = false,
                            modelsError = null
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingModels = false,
                            modelsError = err.message ?: "Failed to load models from allmodels.io"
                        )
                    }
                }
        }
    }

    fun applyModelSelection(modelId: String, applyToCurrentChat: Boolean, setAsDefault: Boolean) {
        val cleanId = modelId.trim()
        if (cleanId.isEmpty()) return
        if (setAsDefault) {
            settingsStore.updateSettings(globalSettings.value.copy(defaultModel = cleanId))
        }
        if (applyToCurrentChat) {
            val current = activeSession.value ?: return
            updateActiveChatSettings(current.copy(model = cleanId))
        }
    }

    fun selectChat(chatId: Long) {
        if (chatId == _activeChatId.value) return
        stopAllAudioAndStreams()
        settingsStore.setLastActiveChatId(chatId)
        _activeChatId.value = chatId
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun startNewChat(customSession: ChatSessionEntity? = null) {
        stopAllAudioAndStreams()
        viewModelScope.launch {
            val template = customSession ?: globalSettings.value.toNewChatSession()
            val newId = repository.createChat(template)
            _activeChatId.value = newId
            _uiState.update { it.copy(errorMessage = null) }
        }
    }

    fun updateActiveChatSettings(updated: ChatSessionEntity) {
        viewModelScope.launch {
            repository.updateChatSettings(updated)
            ttsManager.setSpeechRate(updated.speechRate)
        }
    }

    fun toggleHandsFreeForActiveChat() {
        val current = activeSession.value ?: return
        updateActiveChatSettings(current.copy(handsFreeLoop = !current.handsFreeLoop))
    }

    fun deleteChat(chatId: Long) {
        viewModelScope.launch {
            if (chatId == _activeChatId.value) {
                stopAllAudioAndStreams()
            }
            val nextId = repository.deleteChat(chatId)
            if (chatId == _activeChatId.value) {
                _activeChatId.value = nextId
            }
        }
    }

    fun clearActiveChatHistory() {
        val id = _activeChatId.value
        if (id <= 0L) return
        stopAllAudioAndStreams()
        viewModelScope.launch {
            repository.clearChatMessages(id)
        }
    }

    fun saveGlobalSettings(updated: GlobalSettings) {
        settingsStore.updateSettings(updated)
        ttsManager.setVoiceName(updated.ttsVoiceName)
        ttsManager.setPitch(updated.ttsPitch)
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun refreshCredits() {
        val key = globalSettings.value.apiKey
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingCredits = true, creditsError = null) }
            apiClient.fetchCredits(key)
                .onSuccess { data ->
                    _uiState.update {
                        it.copy(
                            credits = data,
                            isCheckingCredits = false,
                            creditsError = null
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isCheckingCredits = false,
                            creditsError = err.message ?: "Failed to fetch balance"
                        )
                    }
                }
        }
    }

    fun onMicButtonTapped() {
        clearError()
        when (_uiState.value.phase) {
            VoicePhase.IDLE -> startListeningNow()
            VoicePhase.LISTENING -> {
                speechManager.stopListening()
                _uiState.update { it.copy(phase = VoicePhase.IDLE, partialTranscript = "") }
            }
            VoicePhase.THINKING, VoicePhase.SPEAKING -> {
                stopAllAudioAndStreams()
                startListeningNow()
            }
        }
    }

    fun stopAllAudioAndStreams() {
        autoResumeJob?.cancel()
        autoResumeJob = null
        streamJob?.cancel()
        streamJob = null
        speechManager.cancel()
        ttsManager.stop()
        _uiState.update {
            it.copy(
                phase = VoicePhase.IDLE,
                partialTranscript = "",
                streamingAssistantText = "",
                streamingProvider = null,
                rmsLevel = 0f
            )
        }
    }

    fun speakMessage(text: String) {
        val g = globalSettings.value
        val rate = activeSession.value?.speechRate ?: g.defaultSpeechRate
        lastTurnWasVoice = false
        ttsManager.setVoiceName(g.ttsVoiceName)
        ttsManager.setPitch(g.ttsPitch)
        ttsManager.setSpeechRate(rate)
        ttsManager.beginResponseStream()
        ttsManager.enqueueChunk(SentenceChunker.cleanForSpeech(text))
        ttsManager.markResponseStreamComplete()
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun sendTextMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        sendUserTurn(trimmed, fromVoice = false)
    }

    private fun startListeningNow() {
        autoResumeJob?.cancel()
        ttsManager.stop()
        val settings = globalSettings.value
        speechManager.startListening(
            languageTag = settings.sttLanguageTag,
            preferOffline = settings.preferOfflineStt
        )
    }

    private fun sendUserTurn(userText: String, fromVoice: Boolean) {
        val session = activeSession.value ?: return
        val g = globalSettings.value
        val apiKey = g.apiKey
        if (apiKey.isBlank()) {
            _uiState.update {
                it.copy(
                    phase = VoicePhase.IDLE,
                    errorMessage = "Tap the gear icon (bottom-left) to add your AllModels API key."
                )
            }
            return
        }

        autoResumeJob?.cancel()
        streamJob?.cancel()
        lastTurnWasVoice = fromVoice

        streamJob = viewModelScope.launch {
            val chatId = session.id
            repository.addUserMessage(chatId, userText)
            val historyMessages = repository.getMessages(chatId).map {
                ApiMessage(role = it.role, content = it.content)
            }

            _uiState.update {
                it.copy(
                    phase = VoicePhase.THINKING,
                    streamingAssistantText = "",
                    streamingProvider = null,
                    errorMessage = null
                )
            }

            val chunker = SentenceChunker()
            val fullReply = StringBuilder()
            val startNanos = System.nanoTime()
            var firstTokenMs: Long? = null
            var servedByProvider: String? = null

            ttsManager.setVoiceName(g.ttsVoiceName)
            ttsManager.setPitch(g.ttsPitch)
            ttsManager.setSpeechRate(session.speechRate)
            ttsManager.beginResponseStream()

            apiClient.streamChatCompletion(
                apiKey = apiKey,
                config = session.toRequestConfig(),
                history = historyMessages
            ).catch { err ->
                ttsManager.stop()
                _uiState.update {
                    it.copy(
                        phase = VoicePhase.IDLE,
                        streamingAssistantText = "",
                        streamingProvider = null,
                        errorMessage = err.message ?: "Streaming error"
                    )
                }
            }.collect { event ->
                when (event) {
                    is StreamEvent.Token -> {
                        if (firstTokenMs == null) {
                            firstTokenMs = (System.nanoTime() - startNanos) / 1_000_000L
                        }
                        if (!event.provider.isNullOrBlank()) {
                            servedByProvider = event.provider
                        }
                        fullReply.append(event.text)
                        _uiState.update {
                            it.copy(
                                streamingAssistantText = fullReply.toString(),
                                streamingProvider = servedByProvider
                            )
                        }
                        chunker.append(event.text).forEach { sentence ->
                            ttsManager.enqueueChunk(sentence)
                        }
                    }

                    is StreamEvent.Completed -> {
                        if (!event.provider.isNullOrBlank()) {
                            servedByProvider = event.provider
                        }
                        chunker.flush()?.let { remainder ->
                            ttsManager.enqueueChunk(remainder)
                        }
                        val finalText = fullReply.toString().trim()
                        if (finalText.isNotEmpty()) {
                            repository.addAssistantMessage(
                                chatId = chatId,
                                content = finalText,
                                provider = servedByProvider,
                                ttftMs = firstTokenMs
                            )
                        }
                        _uiState.update {
                            it.copy(
                                streamingAssistantText = "",
                                streamingProvider = null
                            )
                        }
                        ttsManager.markResponseStreamComplete()
                    }
                }
            }
        }
    }

    private fun handleAllSpeechFinished() {
        val currentSession = activeSession.value
        val shouldAutoListen = lastTurnWasVoice && (currentSession?.handsFreeLoop == true)
        _uiState.update {
            if (it.phase == VoicePhase.SPEAKING || it.phase == VoicePhase.THINKING) {
                it.copy(phase = VoicePhase.IDLE)
            } else {
                it
            }
        }
        if (shouldAutoListen) {
            autoResumeJob?.cancel()
            autoResumeJob = viewModelScope.launch {
                delay(350)
                if (_uiState.value.phase == VoicePhase.IDLE) {
                    startListeningNow()
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        autoResumeJob?.cancel()
        streamJob?.cancel()
        speechManager.shutdown()
        ttsManager.shutdown()
    }
}
