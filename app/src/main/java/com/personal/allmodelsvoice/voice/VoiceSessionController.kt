package com.personal.allmodelsvoice.voice

import android.content.Context
import com.personal.allmodelsvoice.data.ChatMessageEntity
import com.personal.allmodelsvoice.data.ChatRepository
import com.personal.allmodelsvoice.data.ChatSessionEntity
import com.personal.allmodelsvoice.data.ChatSessionSummary
import com.personal.allmodelsvoice.data.GlobalSettings
import com.personal.allmodelsvoice.data.GlobalSettingsStore
import com.personal.allmodelsvoice.network.AllModelsClient
import com.personal.allmodelsvoice.network.ApiMessage
import com.personal.allmodelsvoice.network.CatalogModel
import com.personal.allmodelsvoice.network.CreditsData
import com.personal.allmodelsvoice.network.StreamEvent
import com.personal.allmodelsvoice.ui.VoicePhase
import com.personal.allmodelsvoice.ui.VoiceUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

/**
 * Application-scoped controller that owns the voice pipeline (STT, streaming SSE LLM,
 * streaming TTS, AudioFocus) so both VoiceSessionService (background foreground service)
 * and VoiceChatViewModel (Compose UI) share one live session state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceSessionController(
    context: Context,
    private val repository: ChatRepository,
    private val settingsStore: GlobalSettingsStore,
    private val apiClient: AllModelsClient
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioFocus = VoiceAudioFocusHelper(appContext)

    val globalSettings: StateFlow<GlobalSettings> = settingsStore.settings

    private val _activeChatId = MutableStateFlow(-1L)
    val activeChatId: StateFlow<Long> = _activeChatId.asStateFlow()

    val chatSummaries: StateFlow<List<ChatSessionSummary>> = repository
        .observeChatSummaries()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val activeSession: StateFlow<ChatSessionEntity?> = _activeChatId
        .flatMapLatest { id -> if (id > 0L) repository.observeSession(id) else flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val messages: StateFlow<List<ChatMessageEntity>> = _activeChatId
        .flatMapLatest { id -> if (id > 0L) repository.observeMessages(id) else flowOf(emptyList()) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _uiState = MutableStateFlow(VoiceUiState())
    val uiState: StateFlow<VoiceUiState> = _uiState.asStateFlow()

    private var streamJob: Job? = null
    private var autoResumeJob: Job? = null
    private var lastTurnWasVoice: Boolean = false
    private var consecutiveSilenceRetries: Int = 0

    private val ttsManager = StreamingTtsManager(
        context = appContext,
        onSpeakingStateChanged = { speaking ->
            if (speaking) {
                audioFocus.requestFocus()
            }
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
        },
        onTtsError = { message ->
            _uiState.update { it.copy(errorMessage = message) }
        }
    )

    private val speechManager = AndroidSpeechInputManager(
        context = appContext,
        onListeningStateChanged = { listening ->
            if (listening) {
                audioFocus.requestFocus()
            }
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
        onAudioLevelChanged = { rms ->
            _uiState.update { it.copy(rmsLevel = rms) }
        },
        onPartialTranscript = { partial ->
            _uiState.update { it.copy(partialTranscript = partial) }
        },
        onFinalTranscript = { transcript ->
            consecutiveSilenceRetries = 0
            _uiState.update { it.copy(partialTranscript = "") }
            sendUserTurn(transcript, fromVoice = true)
        },
        onSpeechError = { message, isRecoverableSilence ->
            val shouldQuietRetry = isRecoverableSilence &&
                _uiState.value.backgroundSessionActive &&
                activeSession.value?.handsFreeLoop == true &&
                lastTurnWasVoice &&
                consecutiveSilenceRetries < MAX_BG_SILENCE_RETRIES

            if (shouldQuietRetry) {
                consecutiveSilenceRetries++
                _uiState.update { it.copy(phase = VoicePhase.IDLE, partialTranscript = "") }
                scheduleAutoListen(delayMs = 1_200L)
            } else {
                consecutiveSilenceRetries = 0
                audioFocus.abandonFocus()
                _uiState.update { state ->
                    state.copy(
                        phase = VoicePhase.IDLE,
                        partialTranscript = "",
                        errorMessage = if (isRecoverableSilence) null else message
                    )
                }
            }
        }
    )

    init {
        scope.launch {
            val initialId = repository.getOrCreateInitialChat()
            _activeChatId.value = initialId
        }
        syncTtsPreferences()
    }

    fun setBackgroundServiceRunning(running: Boolean) {
        _uiState.update { it.copy(backgroundSessionActive = running) }
    }

    fun setBackgroundHandsFreePreference(enabled: Boolean) {
        settingsStore.updateSettings(globalSettings.value.copy(backgroundHandsFreeEnabled = enabled))
        if (!enabled) {
            VoiceSessionService.stop(appContext)
        }
    }

    fun startBackgroundSession(startListeningImmediately: Boolean = false) {
        settingsStore.updateSettings(globalSettings.value.copy(backgroundHandsFreeEnabled = true))
        VoiceSessionService.start(appContext, startListeningImmediately)
    }

    fun stopBackgroundSession() {
        stopAllAudioAndStreams()
        settingsStore.updateSettings(globalSettings.value.copy(backgroundHandsFreeEnabled = false))
        VoiceSessionService.stop(appContext)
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
        audioFocus.requestFocus()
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
        scope.launch {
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
        scope.launch {
            if (customSession != null) {
                val cleanPrompt = customSession.systemPrompt.trim()
                if (cleanPrompt != globalSettings.value.defaultSystemPrompt) {
                    settingsStore.updateSettings(
                        globalSettings.value.copy(defaultSystemPrompt = cleanPrompt)
                    )
                }
            }
            val template = customSession ?: globalSettings.value.toNewChatSession()
            val newId = repository.createChat(template)
            _activeChatId.value = newId
            _uiState.update { it.copy(errorMessage = null) }
        }
    }

    fun updateActiveChatSettings(updated: ChatSessionEntity) {
        scope.launch {
            val cleanPrompt = updated.systemPrompt.trim()
            if (cleanPrompt != globalSettings.value.defaultSystemPrompt) {
                settingsStore.updateSettings(
                    globalSettings.value.copy(defaultSystemPrompt = cleanPrompt)
                )
            }
            repository.updateChatSettings(updated.copy(systemPrompt = cleanPrompt))
            ttsManager.setSpeechRate(updated.speechRate)
        }
    }

    fun closeCurrentChat(onAlreadyEmpty: () -> Unit) {
        stopAllAudioAndStreams()
        scope.launch {
            val currentId = _activeChatId.value
            val count = if (currentId > 0L) repository.getMessageCount(currentId) else 0
            if (count > 0) {
                val freshId = repository.openOrReuseFreshEmptyChat()
                _activeChatId.value = freshId
                _uiState.update { it.copy(errorMessage = null) }
            } else {
                onAlreadyEmpty()
            }
        }
    }

    fun toggleHandsFreeForActiveChat() {
        val current = activeSession.value ?: return
        updateActiveChatSettings(current.copy(handsFreeLoop = !current.handsFreeLoop))
    }

    fun deleteChat(chatId: Long) {
        scope.launch {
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
        scope.launch {
            repository.clearChatMessages(id)
        }
    }

    fun saveGlobalSettings(updated: GlobalSettings) {
        settingsStore.updateSettings(updated)
        ttsManager.setVoiceName(updated.ttsVoiceName)
        ttsManager.setPitch(updated.ttsPitch)
        if (!updated.backgroundHandsFreeEnabled && _uiState.value.backgroundSessionActive) {
            VoiceSessionService.stop(appContext)
        }
        _uiState.update { it.copy(errorMessage = null) }
    }

    suspend fun verifyAndSaveApiKey(rawKey: String): com.personal.allmodelsvoice.network.ApiKeyVerificationResult {
        val result = apiClient.verifyApiKey(rawKey)
        when (result) {
            is com.personal.allmodelsvoice.network.ApiKeyVerificationResult.ValidWithBalance -> {
                settingsStore.saveApiKey(rawKey)
                _uiState.update {
                    it.copy(
                        credits = result.credits,
                        creditsError = null,
                        errorMessage = null
                    )
                }
            }
            is com.personal.allmodelsvoice.network.ApiKeyVerificationResult.ValidZeroBalance -> {
                settingsStore.saveApiKey(rawKey)
                _uiState.update {
                    it.copy(
                        credits = result.credits,
                        creditsError = null,
                        errorMessage = null
                    )
                }
            }
            else -> Unit
        }
        return result
    }

    suspend fun testModelRoute(rawKey: String): Result<String> {
        val config = activeSession.value?.toRequestConfig()
            ?: globalSettings.value.toNewChatSession().toRequestConfig()
        return apiClient.testModelRoute(rawKey, config)
    }

    fun clearApiKey() {
        stopAllAudioAndStreams()
        settingsStore.clearApiKey()
        _uiState.update { it.copy(credits = null, creditsError = null) }
    }

    fun refreshCredits() {
        val key = globalSettings.value.apiKey
        scope.launch {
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

    fun onMicButtonTapped(calledFromForegroundUi: Boolean = true) {
        clearError()
        if (calledFromForegroundUi &&
            globalSettings.value.backgroundHandsFreeEnabled &&
            !_uiState.value.backgroundSessionActive
        ) {
            VoiceSessionService.start(appContext, startListeningImmediately = false)
        }

        when (_uiState.value.phase) {
            VoicePhase.IDLE -> {
                consecutiveSilenceRetries = 0
                startListeningNow()
            }
            VoicePhase.LISTENING -> {
                speechManager.stopListening()
                audioFocus.abandonFocus()
                _uiState.update { it.copy(phase = VoicePhase.IDLE, partialTranscript = "") }
            }
            VoicePhase.THINKING, VoicePhase.SPEAKING -> {
                // Instant barge-in: stop stream + stop TTS, then start listening immediately.
                stopAllAudioAndStreams()
                consecutiveSilenceRetries = 0
                startListeningNow()
            }
        }
    }

    fun startListeningFromService() {
        clearError()
        consecutiveSilenceRetries = 0
        startListeningNow()
    }

    fun stopAllAudioAndStreams() {
        autoResumeJob?.cancel()
        autoResumeJob = null
        streamJob?.cancel()
        streamJob = null
        consecutiveSilenceRetries = 0
        speechManager.cancel()
        ttsManager.stop()
        audioFocus.abandonFocus()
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
        clearError()
        if (audioFocus.isMediaVolumeMuted()) {
            _uiState.update {
                it.copy(errorMessage = "Media volume is muted (0). Press Volume Up to hear speech.")
            }
        }
        audioFocus.requestFocus()
        ttsManager.setVoiceName(g.ttsVoiceName)
        ttsManager.setPitch(g.ttsPitch)
        ttsManager.setSpeechRate(rate)
        ttsManager.beginResponseStream()

        val chunker = SentenceChunker()
        val chunks = chunker.append(text)
        chunks.forEach { ttsManager.enqueueChunk(it) }
        chunker.flush()?.let { ttsManager.enqueueChunk(it) }
        ttsManager.markResponseStreamComplete()
    }

    fun reportDiagnosticError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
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
        audioFocus.requestFocus()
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
            audioFocus.abandonFocus()
            _uiState.update {
                it.copy(
                    phase = VoicePhase.IDLE,
                    errorMessage = "Open Menu -> Settings to add your AllModels API key."
                )
            }
            return
        }

        autoResumeJob?.cancel()
        streamJob?.cancel()
        lastTurnWasVoice = fromVoice

        streamJob = scope.launch {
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
                audioFocus.abandonFocus()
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
            scheduleAutoListen(delayMs = 380L)
        } else {
            audioFocus.abandonFocus()
        }
    }

    private fun scheduleAutoListen(delayMs: Long) {
        autoResumeJob?.cancel()
        autoResumeJob = scope.launch {
            delay(delayMs)
            if (_uiState.value.phase == VoicePhase.IDLE) {
                startListeningNow()
            }
        }
    }

    companion object {
        private const val MAX_BG_SILENCE_RETRIES = 1
    }
}
