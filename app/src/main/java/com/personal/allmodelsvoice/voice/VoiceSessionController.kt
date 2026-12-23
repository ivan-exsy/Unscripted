package com.personal.allmodelsvoice.voice

import android.content.Context
import com.personal.allmodelsvoice.data.ChatMessageEntity
import com.personal.allmodelsvoice.data.ChatRepository
import com.personal.allmodelsvoice.data.ChatSessionEntity
import com.personal.allmodelsvoice.data.ChatSessionSummary
import com.personal.allmodelsvoice.data.GlobalSettings
import com.personal.allmodelsvoice.data.GlobalSettingsStore
import com.personal.allmodelsvoice.network.AllModelsClient
import com.personal.allmodelsvoice.network.ApiKeyVerificationResult
import com.personal.allmodelsvoice.network.ApiMessage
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
 * streaming TTS, AudioFocus) so both VoiceSessionService (automatic background foreground service)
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

    private val audioFocus = VoiceAudioFocusHelper(appContext) {
        // Safety: if a phone call or another audio app claims focus, shut off mic listening.
        if (_uiState.value.isTalkSessionActive) {
            scope.launch {
                endTalkSession(notice = "Voice paused: another app or call took audio focus.")
            }
        }
    }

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
    private var idleWatchdogJob: Job? = null
    private var cloudVoiceRefreshJob: Job? = null
    private var lastTurnWasVoice: Boolean = false
    private var consecutiveSilenceRetries: Int = 0
    private var cloudVoices: List<TtsVoiceOption> = CloudVoiceCatalog.builtInFishS3ProVoices()

    private val ttsManager = StreamingTtsManager(
        context = appContext,
        onSpeakingStateChanged = { speaking ->
            handleTtsSpeakingStateChanged(speaking)
        },
        onAllSpeechFinished = {
            handleAllSpeechFinished()
        },
        onEngineReady = {
            syncTtsPreferences()
            refreshVoices(fetchCloudCatalog = false)
        },
        onTtsError = { message ->
            _uiState.update { it.copy(errorMessage = message) }
        }
    )

    private val cloudTtsPlayer = AllModelsCloudTtsPlayer(
        context = appContext,
        apiClient = apiClient,
        onSpeakingStateChanged = { speaking ->
            handleTtsSpeakingStateChanged(speaking)
        },
        onAllSpeechFinished = {
            handleAllSpeechFinished()
        },
        onTtsError = { message ->
            _uiState.update { it.copy(errorMessage = message) }
        }
    )

    private fun handleTtsSpeakingStateChanged(speaking: Boolean) {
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
    }

    private val speechManager = AndroidSpeechInputManager(
        context = appContext,
        onListeningStateChanged = { listening -> handleSttListeningStateChanged(listening) },
        onAudioLevelChanged = { rms -> _uiState.update { it.copy(rmsLevel = rms) } },
        onPartialTranscript = { partial -> _uiState.update { it.copy(partialTranscript = partial) } },
        onFinalTranscript = { transcript -> handleSttFinalTranscript(transcript) },
        onSpeechError = { message, isRecoverableSilence ->
            handleSttError(message, isRecoverableSilence)
        }
    )

    private val cloudSttManager = AllModelsCloudSttManager(
        context = appContext,
        apiClient = apiClient,
        onListeningStateChanged = { listening -> handleSttListeningStateChanged(listening) },
        onAudioLevelChanged = { rms -> _uiState.update { it.copy(rmsLevel = rms) } },
        onPartialTranscript = { partial -> _uiState.update { it.copy(partialTranscript = partial) } },
        onFinalTranscript = { transcript -> handleSttFinalTranscript(transcript) },
        onSpeechError = { message, isRecoverableSilence ->
            handleSttError(message, isRecoverableSilence)
        }
    )

    private fun handleSttListeningStateChanged(listening: Boolean) {
        _uiState.update { state ->
            if (listening) {
                state.copy(phase = VoicePhase.LISTENING, errorMessage = null)
            } else if (state.phase == VoicePhase.LISTENING) {
                state.copy(phase = VoicePhase.IDLE, partialTranscript = "")
            } else {
                state
            }
        }
    }

    private fun handleSttFinalTranscript(transcript: String) {
        consecutiveSilenceRetries = 0
        resetIdleWatchdog()
        _uiState.update { it.copy(partialTranscript = "") }
        sendUserTurn(transcript, fromVoice = true)
    }

    private fun handleSttError(message: String, isRecoverableSilence: Boolean) {
        val sessionActive = _uiState.value.isTalkSessionActive
        if (isRecoverableSilence && sessionActive && consecutiveSilenceRetries < MAX_SILENCE_RETRIES) {
            // Allow 1 gentle retry in case the user paused before speaking, then auto-stop to avoid idle BG listening.
            consecutiveSilenceRetries++
            _uiState.update { it.copy(phase = VoicePhase.IDLE, partialTranscript = "") }
            scheduleAutoListen(delayMs = 900L)
        } else if (sessionActive) {
            val reason = if (isRecoverableSilence) {
                "Mic turned off automatically after silence."
            } else {
                message
            }
            endTalkSession(notice = reason)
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

    init {
        scope.launch {
            val initialId = repository.getOrCreateInitialChat()
            _activeChatId.value = initialId
        }
        syncTtsPreferences()
        refreshVoices(fetchCloudCatalog = false)
    }

    private fun stopAllTts() {
        ttsManager.stop()
        cloudTtsPlayer.stop()
    }

    private fun stopAllStt() {
        speechManager.cancel()
        cloudSttManager.cancel()
    }

    fun setBackgroundServiceRunning(running: Boolean) {
        _uiState.update { it.copy(backgroundSessionActive = running) }
    }

    /**
     * Central Talk button toggle:
     * - Tap 1 (when OFF): Latches into active Hands-Free mode, automatically starts the
     *   background microphone service (while app is in foreground so switching apps works seamlessly),
     *   and begins listening.
     * - Tap 2 (when ON): Turns listening mode, mic, TTS, and background service completely OFF.
     */
    fun onTalkButtonToggled(calledFromForegroundUi: Boolean = true) {
        clearError()
        if (_uiState.value.isTalkSessionActive) {
            endTalkSession()
            return
        }

        val apiKey = globalSettings.value.apiKey
        if (apiKey.isBlank()) {
            _uiState.update {
                it.copy(errorMessage = "Tap Set Key to connect your AllModels API key first.")
            }
            return
        }

        consecutiveSilenceRetries = 0
        _uiState.update { it.copy(isTalkSessionActive = true, errorMessage = null) }
        resetIdleWatchdog()

        // Start microphone foreground service automatically from foreground so switching apps keeps hands-free live.
        if (calledFromForegroundUi && !_uiState.value.backgroundSessionActive) {
            VoiceSessionService.start(appContext, startListeningImmediately = false)
        }

        startListeningNow()
    }

    /**
     * Interrupts current AI speech/stream without ending the latched hands-free session:
     * immediately opens the mic so the user can speak right away.
     */
    fun interruptAndListen() {
        if (!_uiState.value.isTalkSessionActive) {
            stopAllAudioAndStreams()
            return
        }
        autoResumeJob?.cancel()
        autoResumeJob = null
        streamJob?.cancel()
        streamJob = null
        stopAllTts()
        consecutiveSilenceRetries = 0
        resetIdleWatchdog()
        _uiState.update {
            it.copy(
                phase = VoicePhase.IDLE,
                streamingAssistantText = "",
                streamingProvider = null
            )
        }
        startListeningNow()
    }

    /**
     * Turns hands-free listening mode, mic, TTS, streams, and background service completely OFF.
     */
    fun endTalkSession(notice: String? = null) {
        idleWatchdogJob?.cancel()
        idleWatchdogJob = null
        autoResumeJob?.cancel()
        autoResumeJob = null
        streamJob?.cancel()
        streamJob = null
        consecutiveSilenceRetries = 0
        stopAllStt()
        stopAllTts()
        audioFocus.abandonFocus()
        if (_uiState.value.backgroundSessionActive) {
            VoiceSessionService.stop(appContext)
        }
        _uiState.update {
            it.copy(
                isTalkSessionActive = false,
                phase = VoicePhase.IDLE,
                partialTranscript = "",
                streamingAssistantText = "",
                streamingProvider = null,
                rmsLevel = 0f,
                errorMessage = notice
            )
        }
    }

    fun startListeningFromService() {
        clearError()
        consecutiveSilenceRetries = 0
        _uiState.update { it.copy(isTalkSessionActive = true) }
        resetIdleWatchdog()
        startListeningNow()
    }

    private fun resetIdleWatchdog() {
        idleWatchdogJob?.cancel()
        idleWatchdogJob = scope.launch {
            delay(IDLE_SESSION_TIMEOUT_MS)
            if (_uiState.value.isTalkSessionActive) {
                endTalkSession(notice = "Mic turned off after 5 minutes of inactivity.")
            }
        }
    }

    private fun syncTtsPreferences() {
        val current = globalSettings.value
        if (!CloudVoiceCatalog.isCloudVoice(current.ttsVoiceName)) {
            ttsManager.setVoiceName(current.ttsVoiceName)
        }
        ttsManager.setPitch(current.ttsPitch)
        ttsManager.setSpeechRate(activeSession.value?.speechRate ?: current.defaultSpeechRate)
    }

    private fun publishMergedVoices() {
        val g = globalSettings.value
        val engineLabel = if (CloudVoiceCatalog.isCloudVoice(g.ttsVoiceName)) {
            "AllModels Cloud (fish/s3-pro)"
        } else {
            ttsManager.getActiveEngineName()
        }
        _uiState.update {
            it.copy(
                activeTtsEngine = engineLabel,
                availableVoices = cloudVoices + ttsManager.getAvailableVoices()
            )
        }
    }

    fun refreshVoices(fetchCloudCatalog: Boolean = true) {
        publishMergedVoices()
        if (!fetchCloudCatalog) return
        cloudVoiceRefreshJob?.cancel()
        cloudVoiceRefreshJob = scope.launch {
            apiClient.fetchOfficialVoices(CloudVoiceCatalog.FISH_S3_PRO_MODEL_ID)
                .onSuccess { entries ->
                    cloudVoices = CloudVoiceCatalog.fromApiEntries(entries)
                    publishMergedVoices()
                }
        }
    }

    fun previewVoice(voiceName: String, rate: Float? = null, pitch: Float? = null) {
        val g = globalSettings.value
        val resolvedRate = rate ?: activeSession.value?.speechRate ?: g.defaultSpeechRate
        clearError()
        stopAllTts()
        if (audioFocus.isMediaVolumeMuted()) {
            _uiState.update {
                it.copy(errorMessage = "Media volume is muted (0). Press Volume Up to hear speech.")
            }
        }
        audioFocus.requestFocus()
        val cloudSpec = CloudVoiceCatalog.parseVoiceKey(voiceName)
        if (cloudSpec != null) {
            val sampleUrl = cloudVoices.firstOrNull { it.name == voiceName.trim() }?.previewUrl
            cloudTtsPlayer.previewVoice(
                apiKey = g.apiKey,
                modelId = cloudSpec.modelId,
                voiceId = cloudSpec.voiceId,
                speed = resolvedRate,
                fallbackPreviewUrl = sampleUrl
            )
        } else {
            ttsManager.previewVoice(
                voiceName = voiceName,
                rate = resolvedRate,
                pitch = pitch ?: g.ttsPitch
            )
        }
    }

    fun selectVoice(voiceName: String) {
        val clean = voiceName.trim()
        val updated = globalSettings.value.copy(ttsVoiceName = clean)
        settingsStore.updateSettings(updated)
        if (!CloudVoiceCatalog.isCloudVoice(clean)) {
            ttsManager.setVoiceName(clean)
        }
        publishMergedVoices()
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
        endTalkSession()
        settingsStore.setLastActiveChatId(chatId)
        _activeChatId.value = chatId
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun startNewChat(customSession: ChatSessionEntity? = null) {
        endTalkSession()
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
        endTalkSession()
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

    fun deleteChat(chatId: Long) {
        scope.launch {
            if (chatId == _activeChatId.value) {
                endTalkSession()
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
        endTalkSession()
        scope.launch {
            repository.clearChatMessages(id)
        }
    }

    fun saveGlobalSettings(updated: GlobalSettings) {
        settingsStore.updateSettings(updated)
        if (!CloudVoiceCatalog.isCloudVoice(updated.ttsVoiceName)) {
            ttsManager.setVoiceName(updated.ttsVoiceName)
        }
        ttsManager.setPitch(updated.ttsPitch)
        publishMergedVoices()
        _uiState.update { it.copy(errorMessage = null) }
    }

    suspend fun verifyAndSaveApiKey(rawKey: String): ApiKeyVerificationResult {
        val result = apiClient.verifyApiKey(rawKey)
        when (result) {
            is ApiKeyVerificationResult.ValidWithBalance -> {
                settingsStore.saveApiKey(rawKey)
                _uiState.update {
                    it.copy(
                        credits = result.credits,
                        creditsError = null,
                        errorMessage = null
                    )
                }
            }
            is ApiKeyVerificationResult.ValidZeroBalance -> {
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
        endTalkSession()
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

    fun stopAllAudioAndStreams() {
        endTalkSession()
    }

    fun speakMessage(text: String) {
        val g = globalSettings.value
        val rate = activeSession.value?.speechRate ?: g.defaultSpeechRate
        lastTurnWasVoice = false
        clearError()
        stopAllTts()
        if (audioFocus.isMediaVolumeMuted()) {
            _uiState.update {
                it.copy(errorMessage = "Media volume is muted (0). Press Volume Up to hear speech.")
            }
        }
        audioFocus.requestFocus()

        val cloudSpec = CloudVoiceCatalog.parseVoiceKey(g.ttsVoiceName)
        val chunker = SentenceChunker()
        val chunks = chunker.append(text)
        val remainder = chunker.flush()

        if (cloudSpec != null) {
            if (g.apiKey.isBlank()) {
                _uiState.update {
                    it.copy(errorMessage = "Connect your AllModels API key first to use ${cloudSpec.modelId}.")
                }
                return
            }
            cloudTtsPlayer.beginResponseStream(
                apiKey = g.apiKey,
                modelId = cloudSpec.modelId,
                voiceId = cloudSpec.voiceId,
                speed = rate
            )
            chunks.forEach { cloudTtsPlayer.enqueueChunk(it) }
            remainder?.let { cloudTtsPlayer.enqueueChunk(it) }
            cloudTtsPlayer.markResponseStreamComplete()
        } else {
            ttsManager.setVoiceName(g.ttsVoiceName)
            ttsManager.setPitch(g.ttsPitch)
            ttsManager.setSpeechRate(rate)
            ttsManager.beginResponseStream()
            chunks.forEach { ttsManager.enqueueChunk(it) }
            remainder?.let { ttsManager.enqueueChunk(it) }
            ttsManager.markResponseStreamComplete()
        }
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

    fun selectSttEngine(engine: SttEngine) {
        val current = globalSettings.value
        if (current.sttEngine == engine) return
        val wasListening = _uiState.value.phase == VoicePhase.LISTENING
        settingsStore.updateSettings(current.copy(sttEngine = engine))
        if (wasListening && _uiState.value.isTalkSessionActive) {
            stopAllStt()
            startListeningNow()
        }
    }

    fun selectSttLanguage(languageTag: String) {
        val clean = LanguageCatalog.normalizeTag(languageTag)
        val current = globalSettings.value
        val wasListening = _uiState.value.phase == VoicePhase.LISTENING
        settingsStore.updateSettings(current.copy(sttLanguageTag = clean))
        if (wasListening && _uiState.value.isTalkSessionActive) {
            stopAllStt()
            startListeningNow()
        }
    }

    private fun startListeningNow() {
        autoResumeJob?.cancel()
        stopAllTts()
        stopAllStt()
        // Release our playback focus so mic input acquires audio focus cleanly.
        audioFocus.abandonFocus()
        val settings = globalSettings.value
        val cloudModelId = settings.sttEngine.cloudModelId
        if (cloudModelId != null && settings.apiKey.isNotBlank()) {
            cloudSttManager.startListening(
                apiKey = settings.apiKey,
                modelId = cloudModelId,
                languageTag = settings.sttLanguageTag
            )
        } else {
            speechManager.startListening(
                languageTag = settings.sttLanguageTag,
                allowedLanguages = LanguageCatalog.resolveAllowedLanguages(settings.sttAllowedLanguages),
                preferOffline = settings.preferOfflineStt
            )
        }
    }

    private fun sendUserTurn(userText: String, fromVoice: Boolean) {
        val session = activeSession.value ?: return
        val g = globalSettings.value
        val apiKey = g.apiKey
        if (apiKey.isBlank()) {
            endTalkSession(notice = "Tap Set Key to connect your AllModels API key first.")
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

            stopAllTts()
            val cloudSpec = CloudVoiceCatalog.parseVoiceKey(g.ttsVoiceName)
            if (cloudSpec != null) {
                cloudTtsPlayer.beginResponseStream(
                    apiKey = apiKey,
                    modelId = cloudSpec.modelId,
                    voiceId = cloudSpec.voiceId,
                    speed = session.speechRate
                )
            } else {
                ttsManager.setVoiceName(g.ttsVoiceName)
                ttsManager.setPitch(g.ttsPitch)
                ttsManager.setSpeechRate(session.speechRate)
                ttsManager.beginResponseStream()
            }

            apiClient.streamChatCompletion(
                apiKey = apiKey,
                config = session.toRequestConfig(),
                history = historyMessages
            ).catch { err ->
                stopAllTts()
                audioFocus.abandonFocus()
                endTalkSession(notice = err.message ?: "Streaming error")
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
                            if (cloudSpec != null) {
                                cloudTtsPlayer.enqueueChunk(sentence)
                            } else {
                                ttsManager.enqueueChunk(sentence)
                            }
                        }
                    }

                    is StreamEvent.Completed -> {
                        if (!event.provider.isNullOrBlank()) {
                            servedByProvider = event.provider
                        }
                        chunker.flush()?.let { remainder ->
                            if (cloudSpec != null) {
                                cloudTtsPlayer.enqueueChunk(remainder)
                            } else {
                                ttsManager.enqueueChunk(remainder)
                            }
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
                        if (cloudSpec != null) {
                            cloudTtsPlayer.markResponseStreamComplete()
                        } else {
                            ttsManager.markResponseStreamComplete()
                        }
                    }
                }
            }
        }
    }

    private fun handleAllSpeechFinished() {
        val shouldContinueHandsFree = lastTurnWasVoice && _uiState.value.isTalkSessionActive
        _uiState.update {
            if (it.phase == VoicePhase.SPEAKING || it.phase == VoicePhase.THINKING) {
                it.copy(phase = VoicePhase.IDLE)
            } else {
                it
            }
        }
        if (shouldContinueHandsFree) {
            resetIdleWatchdog()
            scheduleAutoListen(delayMs = 380L)
        } else {
            audioFocus.abandonFocus()
        }
    }

    private fun scheduleAutoListen(delayMs: Long) {
        autoResumeJob?.cancel()
        autoResumeJob = scope.launch {
            delay(delayMs)
            if (_uiState.value.isTalkSessionActive && _uiState.value.phase == VoicePhase.IDLE) {
                startListeningNow()
            }
        }
    }

    companion object {
        // Safety limit #1: stop mic automatically after 1 gentle retry + 1 silent timeout (~15-20s silence).
        private const val MAX_SILENCE_RETRIES = 1
        // Safety limit #2: hard inactivity cutoff (5 minutes without a completed voice turn).
        private const val IDLE_SESSION_TIMEOUT_MS = 5 * 60 * 1000L
    }
}
