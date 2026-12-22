package com.personal.allmodelsvoice.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

class AndroidSpeechInputManager(
    context: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onRmsChanged: (Float) -> Unit,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onError: (String, Boolean) -> Unit // (message, isRecoverableSilence)
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var manualStopRequested = false

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening(languageTag: String = "", preferOffline: Boolean = false) {
        mainHandler.post {
            if (!isAvailable()) {
                onError(
                    "No Android Speech Recognition service is installed. Install Google Speech Services or type below.",
                    false
                )
                return@post
            }

            manualStopRequested = false
            destroyInternal()

            val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    onListeningChanged(true)
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    // Normalize typical SpeechRecognizer rmsdB (-2..10) to 0..1
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    onRmsChanged(normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    onRmsChanged(0f)
                }

                override fun onError(error: Int) {
                    onListeningChanged(false)
                    onRmsChanged(0f)
                    if (manualStopRequested) return

                    val isSilence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    val message = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Speech recognizer network error. Try enabling Offline STT in Global Settings."
                        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Tap mic to speak again."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                        else -> "Speech recognition error (code $error)."
                    }
                    onError(message, isSilence)
                }

                override fun onResults(results: Bundle?) {
                    onListeningChanged(false)
                    onRmsChanged(0f)
                    val transcript = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (transcript.isNotEmpty()) {
                        onFinalTranscript(transcript)
                    } else if (!manualStopRequested) {
                        onError("Didn't catch that. Tap mic to speak again.", true)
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

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                val lang = languageTag.trim().ifEmpty { Locale.getDefault().toLanguageTag() }
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                if (preferOffline) {
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
            }

            runCatching {
                sr.startListening(intent)
            }.onFailure { err ->
                onListeningChanged(false)
                onError("Failed to start microphone: ${err.message}", false)
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            manualStopRequested = true
            runCatching { recognizer?.stopListening() }
            onListeningChanged(false)
            onRmsChanged(0f)
        }
    }

    fun cancel() {
        mainHandler.post {
            manualStopRequested = true
            destroyInternal()
            onListeningChanged(false)
            onRmsChanged(0f)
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
