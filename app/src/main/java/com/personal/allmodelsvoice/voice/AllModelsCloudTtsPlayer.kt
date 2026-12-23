package com.personal.allmodelsvoice.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.personal.allmodelsvoice.network.AllModelsClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pipelined cloud TTS player for AllModels Audio Router (e.g., fish/s3-pro).
 *
 * As the LLM streams sentences, each sentence is immediately prefetched via
 * POST /oai/audio/speech on Dispatchers.IO while earlier sentences play sequentially
 * through Android's MediaPlayer on STREAM_MUSIC (USAGE_MEDIA + CONTENT_TYPE_SPEECH),
 * minimizing gaps between sentences and supporting instant barge-in / stop.
 */
class AllModelsCloudTtsPlayer(
    context: Context,
    private val apiClient: AllModelsClient,
    private val onSpeakingStateChanged: (Boolean) -> Unit,
    private val onAllSpeechFinished: () -> Unit,
    private val onTtsError: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val cacheDir: File = File(appContext.cacheDir, "cloud_tts_chunks").apply {
        mkdirs()
    }

    private val generationCounter = AtomicInteger(0)
    private val fileSeq = AtomicInteger(0)

    private var activeSessionJob: Job? = null
    private var activeChannel: Channel<Deferred<Result<File>>>? = null
    private var activeApiKey: String = ""
    private var activeModelId: String = CloudVoiceCatalog.FISH_S3_PRO_MODEL_ID
    private var activeVoiceId: String = CloudVoiceCatalog.DEFAULT_FISH_VOICE_ID
    private var activeSpeed: Float = 1.0f

    private val playerLock = Any()
    private var activePlayer: MediaPlayer? = null

    fun beginResponseStream(
        apiKey: String,
        modelId: String,
        voiceId: String,
        speed: Float
    ) {
        stopInternal(notifyIdle = false)
        val gen = generationCounter.incrementAndGet()
        activeApiKey = apiKey
        activeModelId = modelId
        activeVoiceId = voiceId
        activeSpeed = speed.coerceIn(0.5f, 2.0f)

        val channel = Channel<Deferred<Result<File>>>(Channel.UNLIMITED)
        activeChannel = channel

        val sessionJob = SupervisorJob()
        activeSessionJob = sessionJob
        val sessionScope = CoroutineScope(sessionJob + Dispatchers.IO)

        sessionScope.launch {
            var notifiedSpeaking = false
            var surfacedError = false
            try {
                for (deferredFile in channel) {
                    if (generationCounter.get() != gen) break
                    val result = runCatching { deferredFile.await() }.getOrElse { Result.failure(it) }
                    if (generationCounter.get() != gen) {
                        result.getOrNull()?.delete()
                        break
                    }
                    result.onSuccess { mp3File ->
                        try {
                            if (!notifiedSpeaking) {
                                notifiedSpeaking = true
                                mainHandler.post {
                                    if (generationCounter.get() == gen) {
                                        onSpeakingStateChanged(true)
                                    }
                                }
                            }
                            playAudioFile(mp3File, gen)
                        } finally {
                            runCatching { mp3File.delete() }
                        }
                    }.onFailure { err ->
                        if (err !is CancellationException && !surfacedError && generationCounter.get() == gen) {
                            surfacedError = true
                            val msg = err.message?.takeIf { it.isNotBlank() }
                                ?: "Cloud voice synthesis failed."
                            mainHandler.post {
                                if (generationCounter.get() == gen) {
                                    onTtsError(msg)
                                }
                            }
                        }
                    }
                }
            } finally {
                if (generationCounter.get() == gen) {
                    mainHandler.post {
                        if (generationCounter.get() == gen) {
                            onSpeakingStateChanged(false)
                            onAllSpeechFinished()
                        }
                    }
                }
            }
        }
    }

    fun enqueueChunk(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val channel = activeChannel ?: return
        val sessionJob = activeSessionJob ?: return
        if (!sessionJob.isActive) return

        val gen = generationCounter.get()
        val apiKey = activeApiKey
        val modelId = activeModelId
        val voiceId = activeVoiceId
        val speed = activeSpeed

        val fetchScope = CoroutineScope(sessionJob + Dispatchers.IO)
        val deferred = fetchScope.async {
            apiClient.synthesizeSpeech(
                apiKey = apiKey,
                modelId = modelId,
                voiceId = voiceId,
                text = cleaned,
                speed = speed
            ).map { bytes ->
                writeTempMp3(gen, bytes)
            }
        }
        channel.trySend(deferred)
    }

    fun markResponseStreamComplete() {
        activeChannel?.close()
    }

    fun previewVoice(
        apiKey: String,
        modelId: String,
        voiceId: String,
        speed: Float,
        fallbackPreviewUrl: String?
    ) {
        stopInternal(notifyIdle = false)
        val gen = generationCounter.incrementAndGet()
        val sessionJob = SupervisorJob()
        activeSessionJob = sessionJob

        CoroutineScope(sessionJob + Dispatchers.IO).launch {
            var fileToPlay: File? = null
            try {
                val audioBytesResult = if (apiKey.isNotBlank()) {
                    apiClient.synthesizeSpeech(
                        apiKey = apiKey,
                        modelId = modelId,
                        voiceId = voiceId,
                        text = "Hi! This is how my voice sounds in our chat.",
                        speed = speed
                    )
                } else if (!fallbackPreviewUrl.isNullOrBlank()) {
                    apiClient.fetchPublicAudioSample(fallbackPreviewUrl)
                } else {
                    Result.failure(IllegalStateException("Connect your AllModels API key first to preview $modelId."))
                }

                if (generationCounter.get() != gen) return@launch

                audioBytesResult.onSuccess { bytes ->
                    val file = writeTempMp3(gen, bytes)
                    fileToPlay = file
                    mainHandler.post {
                        if (generationCounter.get() == gen) {
                            onSpeakingStateChanged(true)
                        }
                    }
                    playAudioFile(file, gen)
                }.onFailure { err ->
                    if (err !is CancellationException && generationCounter.get() == gen) {
                        mainHandler.post {
                            onTtsError(err.message ?: "Voice preview failed.")
                        }
                    }
                }
            } finally {
                runCatching { fileToPlay?.delete() }
                if (generationCounter.get() == gen) {
                    mainHandler.post {
                        if (generationCounter.get() == gen) {
                            onSpeakingStateChanged(false)
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        stopInternal(notifyIdle = true)
    }

    fun shutdown() {
        stopInternal(notifyIdle = false)
        scope.cancel()
        cleanupCacheDir()
    }

    private fun stopInternal(notifyIdle: Boolean) {
        generationCounter.incrementAndGet()
        activeChannel?.close()
        activeChannel = null
        activeSessionJob?.cancel()
        activeSessionJob = null
        releaseActivePlayer()
        cleanupCacheDir()
        if (notifyIdle) {
            mainHandler.post { onSpeakingStateChanged(false) }
        }
    }

    private fun writeTempMp3(gen: Int, bytes: ByteArray): File {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val file = File(cacheDir, "tts_g${gen}_${fileSeq.incrementAndGet()}.mp3")
        file.writeBytes(bytes)
        return file
    }

    private suspend fun playAudioFile(file: File, gen: Int) = withContext(Dispatchers.IO) {
        if (generationCounter.get() != gen || !file.exists()) return@withContext
        suspendCancellableCoroutine<Unit> { cont ->
            val player = MediaPlayer()
            synchronized(playerLock) {
                if (generationCounter.get() != gen) {
                    runCatching { player.release() }
                    if (cont.isActive) cont.resume(Unit)
                    return@suspendCancellableCoroutine
                }
                activePlayer = player
            }

            fun cleanupAndRelease() {
                synchronized(playerLock) {
                    if (activePlayer === player) {
                        activePlayer = null
                    }
                }
                runCatching {
                    if (player.isPlaying) player.stop()
                }
                runCatching { player.release() }
            }

            cont.invokeOnCancellation {
                cleanupAndRelease()
            }

            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                player.setDataSource(file.absolutePath)
                player.setOnCompletionListener {
                    cleanupAndRelease()
                    if (cont.isActive) cont.resume(Unit)
                }
                player.setOnErrorListener { _, what, extra ->
                    cleanupAndRelease()
                    if (cont.isActive) {
                        cont.resumeWithException(
                            IllegalStateException("Audio playback error ($what/$extra)")
                        )
                    }
                    true
                }
                player.setOnPreparedListener { mp ->
                    if (generationCounter.get() != gen || !cont.isActive) {
                        cleanupAndRelease()
                        if (cont.isActive) cont.resume(Unit)
                    } else {
                        runCatching { mp.start() }.onFailure { err ->
                            cleanupAndRelease()
                            if (cont.isActive) cont.resumeWithException(err)
                        }
                    }
                }
                player.prepareAsync()
            } catch (e: Exception) {
                cleanupAndRelease()
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    private fun releaseActivePlayer() {
        val player = synchronized(playerLock) {
            val current = activePlayer
            activePlayer = null
            current
        }
        if (player != null) {
            runCatching {
                if (player.isPlaying) player.stop()
            }
            runCatching { player.release() }
        }
    }

    private fun cleanupCacheDir() {
        runCatching {
            cacheDir.listFiles()?.forEach { it.delete() }
        }
    }
}
