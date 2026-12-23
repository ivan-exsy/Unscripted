package com.personal.allmodelsvoice.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.personal.allmodelsvoice.network.AllModelsClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * Real-time multilingual Speech-to-Text manager streaming 16kHz mono PCM audio over
 * AllModels native WebSocket (`wss://api.allmodels.io/v1/stt`) using `soniox/stt-rt-v6`.
 *
 * Supports automatic 60+ language detection & mid-sentence code-switching (when languageTag is blank),
 * live partial transcripts, live RMS mic level for visual feedback, acoustic endpointing,
 * and automatic silence timeout compatible with Unscripted's background hands-free safety cutoffs.
 */
class AllModelsCloudSttManager(
    context: Context,
    private val apiClient: AllModelsClient,
    private val onListeningStateChanged: (Boolean) -> Unit,
    private val onAudioLevelChanged: (Float) -> Unit,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onSpeechError: (String, Boolean) -> Unit // (message, isRecoverableSilence)
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private val sessionSeq = AtomicInteger(0)
    private val active = AtomicBoolean(false)

    private val lock = Any()
    private var activeWebSocket: WebSocket? = null
    private var activeAudioRecord: AudioRecord? = null
    private var audioStreamJob: Job? = null
    private var initialSilenceJob: Job? = null
    private var settleFinalizeJob: Job? = null

    private val committedSegments = StringBuilder()
    @Volatile
    private var latestPartial: String = ""
    @Volatile
    private var heardAnySpeechText: Boolean = false
    @Volatile
    private var lastVoiceActivityMs: Long = 0L
    @Volatile
    private var commitSentForCurrentTurn: Boolean = false

    fun startListening(
        apiKey: String,
        modelId: String = SttEngine.ALLMODELS_SONIOX.cloudModelId ?: "soniox/stt-rt-v6",
        languageTag: String = ""
    ) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            mainHandler.post {
                onListeningStateChanged(false)
                onSpeechError("Microphone permission is required.", false)
            }
            return
        }

        cancelInternal(notifyStopped = false)
        val gen = sessionSeq.incrementAndGet()
        active.set(true)
        synchronized(lock) {
            committedSegments.setLength(0)
        }
        latestPartial = ""
        heardAnySpeechText = false
        commitSentForCurrentTurn = false
        lastVoiceActivityMs = System.currentTimeMillis()

        val languageIso = LanguageCatalog.toIso639CodeOrNull(languageTag)

        mainHandler.post {
            if (sessionSeq.get() == gen) {
                onListeningStateChanged(true)
            }
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (sessionSeq.get() != gen || !active.get()) {
                    runCatching { webSocket.close(1000, "cancelled") }
                    return
                }
                startInitialSilenceWatchdog(gen)
                startAudioCaptureLoop(gen, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (sessionSeq.get() != gen || !active.get()) return
                handleServerEvent(gen, webSocket, text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (sessionSeq.get() != gen || !active.get()) return
                val statusCode = response?.code ?: 0
                val body = runCatching { response?.body?.string().orEmpty() }.getOrDefault("")
                val friendly = if (statusCode > 0) {
                    apiClient.parseApiException(statusCode, body).message
                } else {
                    "Soniox STT connection failed: ${t.message ?: "check internet connection"}"
                }
                finishWithError(gen, friendly, isRecoverableSilence = false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (sessionSeq.get() != gen || !active.get()) return
                val text = buildCurrentTranscript()
                if (text.isNotEmpty()) {
                    finishWithTranscript(gen, text)
                } else {
                    finishWithError(gen, "No speech detected.", isRecoverableSilence = true)
                }
            }
        }

        val openResult = apiClient.openRealtimeSttWebSocket(
            apiKey = apiKey,
            modelId = modelId,
            languageIsoCode = languageIso,
            listener = listener
        )

        openResult.onSuccess { ws ->
            synchronized(lock) {
                if (sessionSeq.get() != gen || !active.get()) {
                    runCatching { ws.close(1000, "cancelled") }
                } else {
                    activeWebSocket = ws
                }
            }
        }.onFailure { err ->
            finishWithError(
                gen,
                err.message ?: "Could not open Soniox realtime STT connection.",
                isRecoverableSilence = false
            )
        }
    }

    fun cancel() {
        cancelInternal(notifyStopped = true)
    }

    fun shutdown() {
        cancelInternal(notifyStopped = false)
        scope.cancel()
    }

    private fun startInitialSilenceWatchdog(gen: Int) {
        initialSilenceJob?.cancel()
        initialSilenceJob = scope.launch {
            delay(INITIAL_SILENCE_TIMEOUT_MS)
            if (sessionSeq.get() == gen && active.get() && !heardAnySpeechText) {
                finishWithError(gen, "No speech detected.", isRecoverableSilence = true)
            }
        }
    }

    private fun startAudioCaptureLoop(gen: Int, webSocket: WebSocket) {
        audioStreamJob?.cancel()
        audioStreamJob = scope.launch {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                finishWithError(gen, "Unable to initialize 16kHz microphone capture.", false)
                return@launch
            }
            val bufferSize = (minBuffer * 2).coerceAtLeast(CHUNK_BYTES * 4)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            } catch (e: SecurityException) {
                finishWithError(gen, "Microphone permission is required.", false)
                return@launch
            } catch (e: Exception) {
                finishWithError(gen, "Could not open microphone: ${e.message}", false)
                return@launch
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder.release() }
                finishWithError(gen, "Microphone failed to initialize.", false)
                return@launch
            }

            synchronized(lock) {
                if (sessionSeq.get() != gen || !active.get()) {
                    runCatching { recorder.release() }
                    return@launch
                }
                activeAudioRecord = recorder
            }

            try {
                recorder.startRecording()
                val readBuffer = ByteArray(CHUNK_BYTES)
                while (isActive && sessionSeq.get() == gen && active.get()) {
                    val bytesRead = recorder.read(readBuffer, 0, readBuffer.size)
                    if (bytesRead > 0) {
                        val rmsNormalized = computePcm16NormalizedRms(readBuffer, bytesRead)
                        if (rmsNormalized > VOICE_ACTIVITY_RMS_THRESHOLD) {
                            lastVoiceActivityMs = System.currentTimeMillis()
                        }
                        mainHandler.post {
                            if (sessionSeq.get() == gen && active.get()) {
                                onAudioLevelChanged(rmsNormalized)
                            }
                        }
                        webSocket.send(readBuffer.toByteString(0, bytesRead))

                        // Acoustic backup: if user spoke and has been quiet >1.6s, nudge commit.
                        if (heardAnySpeechText &&
                            !commitSentForCurrentTurn &&
                            System.currentTimeMillis() - lastVoiceActivityMs > LOCAL_QUIET_COMMIT_MS
                        ) {
                            commitSentForCurrentTurn = true
                            runCatching { webSocket.send("""{"type":"stt.audio.commit"}""") }
                            scheduleSettleFinalize(gen, delayMs = 600L)
                        }
                    } else if (bytesRead < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                if (sessionSeq.get() == gen && active.get()) {
                    finishWithError(gen, "Microphone read error: ${e.message}", false)
                }
            } finally {
                releaseAudioRecord(recorder)
            }
        }
    }

    private fun handleServerEvent(gen: Int, webSocket: WebSocket, rawJson: String) {
        val root: JsonObject = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return
        val type = root["type"]?.jsonPrimitive?.content.orEmpty()

        when (type) {
            "stt.transcript.partial" -> {
                val partialText = root["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (partialText.isNotEmpty()) {
                    heardAnySpeechText = true
                    lastVoiceActivityMs = System.currentTimeMillis()
                    initialSilenceJob?.cancel()
                    settleFinalizeJob?.cancel()
                    commitSentForCurrentTurn = false
                }
                latestPartial = partialText
                val display = buildCurrentTranscript()
                if (display.isNotEmpty()) {
                    mainHandler.post {
                        if (sessionSeq.get() == gen && active.get()) {
                            onPartialTranscript(display)
                        }
                    }
                }
            }

            "stt.transcript.final" -> {
                val finalPiece = root["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (finalPiece.isNotEmpty()) {
                    heardAnySpeechText = true
                    initialSilenceJob?.cancel()
                    synchronized(lock) {
                        if (committedSegments.isNotEmpty()) committedSegments.append(' ')
                        committedSegments.append(finalPiece)
                    }
                    latestPartial = ""
                    val display = buildCurrentTranscript()
                    mainHandler.post {
                        if (sessionSeq.get() == gen && active.get()) {
                            onPartialTranscript(display)
                        }
                    }
                    scheduleSettleFinalize(gen, delayMs = FINAL_SETTLE_MS)
                }
            }

            "stt.signal" -> {
                val boundaryState = root["boundary"]?.jsonObject?.get("state")?.jsonPrimitive?.content
                if (boundaryState == "final") {
                    val committed = getCommittedTranscript()
                    if (committed.isNotEmpty()) {
                        finishWithTranscript(gen, buildCurrentTranscript())
                    } else if (latestPartial.isNotEmpty()) {
                        commitSentForCurrentTurn = true
                        runCatching { webSocket.send("""{"type":"stt.audio.commit"}""") }
                        scheduleSettleFinalize(gen, delayMs = 450L)
                    }
                }
            }

            "error", "stt.error" -> {
                val errorObj = root["error"]?.jsonObject
                val code = errorObj?.get("code")?.jsonPrimitive?.content
                    ?: root["code"]?.jsonPrimitive?.content
                val msg = errorObj?.get("message")?.jsonPrimitive?.content
                    ?: root["message"]?.jsonPrimitive?.content
                    ?: "Soniox realtime STT error."
                val friendly = if (code == "provider_not_allowed") {
                    "Blocked by your AllModels Guardrail (provider_not_allowed). Allow 'soniox' on this key or switch STT to Free Android."
                } else {
                    msg
                }
                finishWithError(gen, friendly, isRecoverableSilence = false)
            }
        }
    }

    private fun scheduleSettleFinalize(gen: Int, delayMs: Long) {
        settleFinalizeJob?.cancel()
        settleFinalizeJob = scope.launch {
            delay(delayMs)
            if (sessionSeq.get() == gen && active.get()) {
                val transcript = buildCurrentTranscript()
                if (transcript.isNotEmpty()) {
                    finishWithTranscript(gen, transcript)
                }
            }
        }
    }

    private fun getCommittedTranscript(): String = synchronized(lock) {
        committedSegments.toString().trim()
    }

    private fun buildCurrentTranscript(): String {
        val committed = getCommittedTranscript()
        val partial = latestPartial.trim()
        return when {
            committed.isEmpty() -> partial
            partial.isEmpty() -> committed
            else -> "$committed $partial"
        }
    }

    private fun finishWithTranscript(gen: Int, transcript: String) {
        if (sessionSeq.get() != gen || !active.compareAndSet(true, false)) return
        teardownResources()
        mainHandler.post {
            onAudioLevelChanged(0f)
            onListeningStateChanged(false)
            onFinalTranscript(transcript)
        }
    }

    private fun finishWithError(gen: Int, message: String, isRecoverableSilence: Boolean) {
        if (sessionSeq.get() != gen || !active.compareAndSet(true, false)) return
        teardownResources()
        mainHandler.post {
            onAudioLevelChanged(0f)
            onListeningStateChanged(false)
            onSpeechError(message, isRecoverableSilence)
        }
    }

    private fun cancelInternal(notifyStopped: Boolean) {
        sessionSeq.incrementAndGet()
        active.set(false)
        teardownResources()
        if (notifyStopped) {
            mainHandler.post {
                onAudioLevelChanged(0f)
                onListeningStateChanged(false)
            }
        }
    }

    private fun teardownResources() {
        initialSilenceJob?.cancel()
        initialSilenceJob = null
        settleFinalizeJob?.cancel()
        settleFinalizeJob = null
        audioStreamJob?.cancel()
        audioStreamJob = null

        val ws: WebSocket?
        val recorder: AudioRecord?
        synchronized(lock) {
            ws = activeWebSocket
            activeWebSocket = null
            recorder = activeAudioRecord
            activeAudioRecord = null
        }

        if (recorder != null) {
            releaseAudioRecord(recorder)
        }
        if (ws != null) {
            runCatching { ws.send("""{"type":"stt.session.close"}""") }
            runCatching { ws.close(1000, "done") }
        }
    }

    private fun releaseAudioRecord(recorder: AudioRecord) {
        synchronized(lock) {
            if (activeAudioRecord === recorder) {
                activeAudioRecord = null
            }
        }
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        }
        runCatching { recorder.release() }
    }

    companion object {
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHUNK_BYTES = 3_200 // 100ms of 16kHz 16-bit mono PCM
        private const val INITIAL_SILENCE_TIMEOUT_MS = 8_500L
        private const val FINAL_SETTLE_MS = 650L
        private const val LOCAL_QUIET_COMMIT_MS = 1_600L
        private const val VOICE_ACTIVITY_RMS_THRESHOLD = 0.08f

        internal fun computePcm16NormalizedRms(buffer: ByteArray, length: Int): Float {
            val samples = length / 2
            if (samples <= 0) return 0f
            var sumSquares = 0.0
            var i = 0
            while (i + 1 < length) {
                val low = buffer[i].toInt() and 0xFF
                val high = buffer[i + 1].toInt()
                val sample = ((high shl 8) or low).toShort().toDouble() / 32768.0
                sumSquares += sample * sample
                i += 2
            }
            val rms = sqrt(sumSquares / samples)
            // Scale typical human voice RMS (~0.02..0.28) cleanly into 0..1 visual meter
            return (rms * 4.5).toFloat().coerceIn(0f, 1f)
        }
    }
}
