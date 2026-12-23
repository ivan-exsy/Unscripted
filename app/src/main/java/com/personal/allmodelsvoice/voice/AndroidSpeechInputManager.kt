package com.personal.allmodelsvoice.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

class AndroidSpeechInputManager(
    context: Context,
    private val onListeningStateChanged: (Boolean) -> Unit,
    private val onAudioLevelChanged: (Float) -> Unit,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onSpeechError: (String, Boolean) -> Unit // (message, isRecoverableSilence)
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var manualStopRequested = false

    fun isAvailable(): Boolean {
        val standard = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
        val onDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)
        } else {
            false
        }
        return standard || onDevice
    }

    fun startListening(
        languageTag: String = "",
        allowedLanguages: List<String> = emptyList(),
        preferOffline: Boolean = false
    ) {
        mainHandler.post {
            try {
                if (!isAvailable()) {
                    onListeningStateChanged(false)
                    onSpeechError(
                        "No Android Speech Recognition service is available on this device. Install/enable Google Speech Services or use Type.",
                        false
                    )
                    return@post
                }

                manualStopRequested = false
                destroyInternal()

                val sr = createBestRecognizer(preferOffline)
                if (sr == null) {
                    onListeningStateChanged(false)
                    onSpeechError(
                        "Could not initialize Android SpeechRecognizer. Check default voice input in Android Settings.",
                        false
                    )
                    return@post
                }

                recognizer = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        onListeningStateChanged(true)
                    }

                    override fun onBeginningOfSpeech() = Unit

                    override fun onRmsChanged(rmsdB: Float) {
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        onAudioLevelChanged(normalized)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() {
                        onAudioLevelChanged(0f)
                    }

                    override fun onError(error: Int) {
                        onListeningStateChanged(false)
                        onAudioLevelChanged(0f)
                        if (manualStopRequested) return

                        val isSilence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        val message = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                            SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer client error. Tap mic to retry."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "Speech recognizer network error. Try enabling Offline STT in Settings."
                            SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Tap mic to speak again."
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Tap mic again."
                            SpeechRecognizer.ERROR_SERVER -> "Speech recognition service error. Try enabling Offline STT."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                            else -> "Speech recognition error (code $error)."
                        }
                        onSpeechError(message, isSilence)
                    }

                    override fun onResults(results: Bundle?) {
                        onListeningStateChanged(false)
                        onAudioLevelChanged(0f)
                        val transcript = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (transcript.isNotEmpty()) {
                            onFinalTranscript(transcript)
                        } else if (!manualStopRequested) {
                            onSpeechError("Didn't catch that. Tap mic to speak again.", true)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotEmpty()) {
                            onPartialTranscript(partial)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val cleanLockedLang = LanguageCatalog.normalizeTag(languageTag)
                val resolvedAllowed = allowedLanguages
                    .map { LanguageCatalog.normalizeTag(it) }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .ifEmpty { LanguageCatalog.getDevicePreferredLanguages() }

                val primaryLang = cleanLockedLang.ifEmpty {
                    resolvedAllowed.firstOrNull() ?: Locale.getDefault().toLanguageTag()
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLang)
                    if (cleanLockedLang.isNotEmpty()) {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, cleanLockedLang)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        // Android 14+ native multilingual detection & automatic language switching
                        putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                        putExtra(
                            RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                            RecognizerIntent.LANGUAGE_SWITCH_BALANCED
                        )
                        if (resolvedAllowed.size >= 2) {
                            val allowedArrayList = ArrayList(resolvedAllowed)
                            putStringArrayListExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                                allowedArrayList
                            )
                            putStringArrayListExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                                allowedArrayList
                            )
                        }
                    }
                    if (preferOffline) {
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    }
                }

                onListeningStateChanged(true)
                sr.startListening(intent)
            } catch (t: Throwable) {
                destroyInternal()
                onListeningStateChanged(false)
                onAudioLevelChanged(0f)
                onSpeechError(
                    "Voice input error (${t.javaClass.simpleName}): ${t.message ?: "unable to start microphone"}",
                    false
                )
            }
        }
    }

    private fun createBestRecognizer(preferOffline: Boolean): SpeechRecognizer? {
        if (preferOffline && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val onDevice = runCatching {
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                } else null
            }.getOrNull()
            if (onDevice != null) return onDevice
        }

        val standard = runCatching {
            if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            } else null
        }.getOrNull()
        if (standard != null) return standard

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return runCatching {
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                } else null
            }.getOrNull()
        }
        return null
    }

    fun stopListening() {
        mainHandler.post {
            manualStopRequested = true
            runCatching { recognizer?.stopListening() }
            onListeningStateChanged(false)
            onAudioLevelChanged(0f)
        }
    }

    fun cancel() {
        mainHandler.post {
            manualStopRequested = true
            destroyInternal()
            onListeningStateChanged(false)
            onAudioLevelChanged(0f)
        }
    }

    fun shutdown() {
        cancel()
    }

    private fun destroyInternal() {
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }
}
