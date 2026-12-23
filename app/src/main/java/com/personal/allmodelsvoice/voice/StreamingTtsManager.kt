package com.personal.allmodelsvoice.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class TtsVoiceOption(
    val name: String,
    val displayLabel: String,
    val localeTag: String,
    val isOffline: Boolean,
    val quality: Int,
    val isCloud: Boolean = false,
    val cloudModelId: String? = null,
    val cloudVoiceId: String? = null,
    val subtitle: String? = null,
    val previewUrl: String? = null
)

class StreamingTtsManager(
    context: Context,
    private val onSpeakingStateChanged: (Boolean) -> Unit,
    private val onAllSpeechFinished: () -> Unit,
    private val onEngineReady: () -> Unit = {},
    private val onTtsError: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady: Boolean = false
    @Volatile
    private var initFailed: Boolean = false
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
    private val isFirstChunkOfStream = AtomicBoolean(true)
    private val queuedBeforeReady = mutableListOf<String>()

    init {
        initEngine()
    }

    private fun initEngine() {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    initFailed = false
                    tts?.apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        ensureUsableLanguage(this)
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

                            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                handleUtteranceFinished(utteranceId)
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                if (isCurrentGeneration(utteranceId)) {
                                    mainHandler.post {
                                        onTtsError("TTS playback failed. Try another voice in Settings > Voice (Picker).")
                                    }
                                }
                                handleUtteranceFinished(utteranceId)
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (isCurrentGeneration(utteranceId)) {
                                    mainHandler.post {
                                        onTtsError(
                                            "TTS error (code $errorCode). Check Android TTS voice data in Settings > Voice (Picker)."
                                        )
                                    }
                                }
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
                } else {
                    initFailed = true
                    isReady = false
                    mainHandler.post {
                        onTtsError("Android Text-to-Speech engine failed to initialize (status $status). Check Android TTS Settings.")
                        onSpeakingStateChanged(false)
                    }
                }
            }
        }.onFailure { err ->
            initFailed = true
            isReady = false
            mainHandler.post {
                onTtsError("Could not start Text-to-Speech: ${err.message}")
            }
        }
    }

    private fun ensureUsableLanguage(engine: TextToSpeech) {
        val defaultResult = runCatching { engine.setLanguage(Locale.getDefault()) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (defaultResult == TextToSpeech.LANG_MISSING_DATA || defaultResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            val usResult = runCatching { engine.setLanguage(Locale.US) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (usResult == TextToSpeech.LANG_MISSING_DATA || usResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                runCatching { engine.setLanguage(Locale.ENGLISH) }
            }
        }
    }

    fun getActiveEngineName(): String {
        val engine = runCatching { tts?.defaultEngine }.getOrNull() ?: return "System default TTS"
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
            runCatching { tts?.setSpeechRate(speechRate) }
        }
    }

    fun setPitch(pitch: Float) {
        speechPitch = pitch.coerceIn(0.75f, 1.35f)
        if (isReady) {
            runCatching { tts?.setPitch(speechPitch) }
        }
    }

    fun previewVoice(voiceName: String, rate: Float = speechRate, pitch: Float = speechPitch) {
        if (!isReady) {
            onTtsError("TTS engine is not ready yet. Try again in a moment.")
            return
        }
        val engine = tts ?: return
        generationCounter.incrementAndGet()
        pendingUtterances.set(0)
        streamCompleted = true
        applyPreferredVoiceInternal(engine, voiceName.trim())
        runCatching {
            engine.setSpeechRate(rate.coerceIn(0.6f, 2.0f))
            engine.setPitch(pitch.coerceIn(0.75f, 1.35f))
            val previewId = "preview_${utteranceSeq.incrementAndGet()}"
            val result = engine.speak(
                "Hi! This is how my voice sounds in our chat.",
                TextToSpeech.QUEUE_FLUSH,
                buildSpeakParams(),
                previewId
            )
            if (result != TextToSpeech.SUCCESS) {
                onTtsError("Voice preview failed. Try selecting an offline voice.")
            }
        }.onFailure { err ->
            onTtsError("Voice preview error: ${err.message}")
        }
    }

    /**
     * Prepares a new speech stream without issuing an async tts.stop() right before
     * speak(), instead using QUEUE_FLUSH on the first chunk to avoid Google TTS races.
     */
    fun beginResponseStream() {
        generationCounter.incrementAndGet()
        pendingUtterances.set(0)
        streamCompleted = false
        isFirstChunkOfStream.set(true)
        synchronized(queuedBeforeReady) {
            queuedBeforeReady.clear()
        }
    }

    fun enqueueChunk(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (initFailed) {
            mainHandler.post {
                onTtsError("TTS engine unavailable. Open Settings > Android System TTS Engine Settings.")
            }
            return
        }
        if (!isReady) {
            synchronized(queuedBeforeReady) {
                queuedBeforeReady.add(cleaned)
            }
            return
        }
        // Respect Android's max TTS input length (~4000 chars)
        val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(3500).coerceAtMost(3500)
        if (cleaned.length <= maxLen) {
            enqueueInternal(cleaned)
        } else {
            var start = 0
            while (start < cleaned.length) {
                val end = (start + maxLen).coerceAtMost(cleaned.length)
                enqueueInternal(cleaned.substring(start, end))
                start = end
            }
        }
    }

    fun markResponseStreamComplete() {
        streamCompleted = true
        if (isReady && pendingUtterances.get() <= 0) {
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
        isFirstChunkOfStream.set(true)
        synchronized(queuedBeforeReady) {
            queuedBeforeReady.clear()
        }
        if (isReady) {
            runCatching { tts?.stop() }
        }
        mainHandler.post { onSpeakingStateChanged(false) }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        isReady = false
    }

    private fun buildSpeakParams(): Bundle = Bundle().apply {
        putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
    }

    private fun applyPreferredVoiceInternal(engine: TextToSpeech, voiceName: String) {
        if (voiceName.isBlank()) {
            ensureUsableLanguage(engine)
            return
        }
        val matched = runCatching {
            engine.voices?.firstOrNull {
                it.name == voiceName && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            }
        }.getOrNull()
        if (matched != null) {
            val res = runCatching { engine.setVoice(matched) }.getOrDefault(TextToSpeech.ERROR)
            if (res == TextToSpeech.ERROR) {
                ensureUsableLanguage(engine)
            }
        } else {
            ensureUsableLanguage(engine)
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
        val queueMode = if (isFirstChunkOfStream.compareAndSet(true, false)) {
            TextToSpeech.QUEUE_FLUSH
        } else {
            TextToSpeech.QUEUE_ADD
        }
        pendingUtterances.incrementAndGet()
        val result = runCatching {
            tts?.speak(text, queueMode, buildSpeakParams(), id) ?: TextToSpeech.ERROR
        }.getOrDefault(TextToSpeech.ERROR)

        if (result != TextToSpeech.SUCCESS) {
            mainHandler.post {
                onTtsError("TTS could not speak. Check Settings > Voice (Picker) or Android TTS Settings.")
            }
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
