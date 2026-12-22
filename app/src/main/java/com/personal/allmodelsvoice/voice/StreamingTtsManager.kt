package com.personal.allmodelsvoice.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class TtsVoiceOption(
    val name: String,
    val displayLabel: String,
    val localeTag: String,
    val isOffline: Boolean,
    val quality: Int
)

class StreamingTtsManager(
    context: Context,
    private val onSpeakingStateChanged: (Boolean) -> Unit,
    private val onAllSpeechFinished: () -> Unit,
    private val onEngineReady: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady: Boolean = false
    @Volatile
    private var speechRate: Float = 1.05f
    @Volatile
    private var speechPitch: Float = 1.0f
    @Volatile
    private var preferredVoiceName: String = ""
    @Volatile
    private var streamCompleted: Boolean = true

    private val generationCounter = AtomicInteger(0)
    private val pendingUtterances = AtomicInteger(0)
    private val utteranceSeq = AtomicInteger(0)
    private val queuedBeforeReady = mutableListOf<String>()

    init {
        initEngine()
    }

    private fun initEngine() {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    language = Locale.getDefault()
                    setSpeechRate(speechRate)
                    setPitch(speechPitch)
                    applyPreferredVoiceInternal(this, preferredVoiceName)
                    setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (isCurrentGeneration(utteranceId)) {
                                mainHandler.post { onSpeakingStateChanged(true) }
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            handleUtteranceFinished(utteranceId)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            handleUtteranceFinished(utteranceId)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            handleUtteranceFinished(utteranceId)
                        }
                    })
                }
                isReady = true
                mainHandler.post { onEngineReady() }
                synchronized(queuedBeforeReady) {
                    val toSpeak = queuedBeforeReady.toList()
                    queuedBeforeReady.clear()
                    toSpeak.forEach { enqueueInternal(it) }
                }
            }
        }
    }

    fun getActiveEngineName(): String {
        val engine = tts?.defaultEngine ?: return "System default TTS"
        return when {
            engine.contains("sherpa", ignoreCase = true) -> "Sherpa-ONNX Offline TTS"
            engine.contains("voxsherpa", ignoreCase = true) -> "VoxSherpa Offline TTS"
            engine.contains("google", ignoreCase = true) -> "Google Speech Services"
            engine.contains("samsung", ignoreCase = true) -> "Samsung TTS"
            else -> engine
        }
    }

    fun getAvailableVoices(): List<TtsVoiceOption> {
        if (!isReady) return emptyList()
        val rawVoices = runCatching { tts?.voices.orEmpty() }.getOrDefault(emptySet())
        val deviceLang = Locale.getDefault().language

        return rawVoices
            .filter { voice ->
                !voice.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            }
            .map { voice ->
                TtsVoiceOption(
                    name = voice.name,
                    displayLabel = formatVoiceLabel(voice),
                    localeTag = voice.locale.toLanguageTag(),
                    isOffline = !voice.isNetworkConnectionRequired,
                    quality = voice.quality
                )
            }
            .sortedWith(
                compareByDescending<TtsVoiceOption> { it.localeTag.startsWith(deviceLang, ignoreCase = true) }
                    .thenByDescending { it.isOffline }
                    .thenByDescending { it.quality }
                    .thenBy { it.displayLabel }
            )
    }

    fun setVoiceName(voiceName: String) {
        preferredVoiceName = voiceName.trim()
        if (isReady) {
            tts?.let { applyPreferredVoiceInternal(it, preferredVoiceName) }
        }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.6f, 2.0f)
        if (isReady) {
            tts?.setSpeechRate(speechRate)
        }
    }

    fun setPitch(pitch: Float) {
        speechPitch = pitch.coerceIn(0.75f, 1.35f)
        if (isReady) {
            tts?.setPitch(speechPitch)
        }
    }

    fun previewVoice(voiceName: String, rate: Float = speechRate, pitch: Float = speechPitch) {
        if (!isReady) return
        stop()
        val engine = tts ?: return
        applyPreferredVoiceInternal(engine, voiceName.trim())
        engine.setSpeechRate(rate.coerceIn(0.6f, 2.0f))
        engine.setPitch(pitch.coerceIn(0.75f, 1.35f))
        val previewId = "preview_${utteranceSeq.incrementAndGet()}"
        engine.speak("Hi! This is how my voice sounds in our chat.", TextToSpeech.QUEUE_FLUSH, null, previewId)
    }

    fun beginResponseStream() {
        stop()
        streamCompleted = false
    }

    fun enqueueChunk(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (!isReady) {
            synchronized(queuedBeforeReady) {
                queuedBeforeReady.add(cleaned)
            }
            return
        }
        enqueueInternal(cleaned)
    }

    fun markResponseStreamComplete() {
        streamCompleted = true
        if (pendingUtterances.get() <= 0) {
            mainHandler.post {
                onSpeakingStateChanged(false)
                onAllSpeechFinished()
            }
        }
    }

    fun stop() {
        generationCounter.incrementAndGet()
        pendingUtterances.set(0)
        streamCompleted = true
        synchronized(queuedBeforeReady) {
            queuedBeforeReady.clear()
        }
        if (isReady) {
            tts?.stop()
        }
        mainHandler.post { onSpeakingStateChanged(false) }
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        isReady = false
    }

    private fun applyPreferredVoiceInternal(engine: TextToSpeech, voiceName: String) {
        if (voiceName.isBlank()) {
            engine.language = Locale.getDefault()
            return
        }
        val matched = runCatching {
            engine.voices?.firstOrNull { it.name == voiceName }
        }.getOrNull()
        if (matched != null) {
            engine.voice = matched
        }
    }

    private fun formatVoiceLabel(voice: Voice): String {
        val localeName = voice.locale.displayName.ifBlank { voice.locale.toLanguageTag() }
        val shortCode = voice.name
            .substringAfterLast("#")
            .substringAfterLast("-x-")
            .removeSuffix("-local")
            .removeSuffix("-network")
        val mode = if (voice.isNetworkConnectionRequired) "Net" else "Offline"
        return "$localeName • $shortCode ($mode)"
    }

    private fun enqueueInternal(text: String) {
        val gen = generationCounter.get()
        val id = "g${gen}_u${utteranceSeq.incrementAndGet()}"
        pendingUtterances.incrementAndGet()
        val result = tts?.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        if (result != TextToSpeech.SUCCESS) {
            handleUtteranceFinished(id)
        }
    }

    private fun isCurrentGeneration(utteranceId: String?): Boolean {
        if (utteranceId == null) return false
        return utteranceId.startsWith("g${generationCounter.get()}_")
    }

    private fun handleUtteranceFinished(utteranceId: String?) {
        if (!isCurrentGeneration(utteranceId)) return
        val remaining = pendingUtterances.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0 && streamCompleted) {
            mainHandler.post {
                onSpeakingStateChanged(false)
                onAllSpeechFinished()
            }
        }
    }
}
