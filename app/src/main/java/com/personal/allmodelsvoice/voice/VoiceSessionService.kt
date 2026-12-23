package com.personal.allmodelsvoice.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.personal.allmodelsvoice.MainActivity
import com.personal.allmodelsvoice.R
import com.personal.allmodelsvoice.VoiceChatApp
import com.personal.allmodelsvoice.ui.VoicePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Microphone Foreground Service keeping hands-free voice chat active while
 * another app is on screen or the display is locked, with live notification controls.
 */
class VoiceSessionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isForegroundStarted = false

    private val controller: VoiceSessionController
        get() = (application as VoiceChatApp).voiceController

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_END_SESSION) {
            controller.stopAllAudioAndStreams()
            controller.setBackgroundHandsFreePreference(false)
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPerm) {
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        if (!isForegroundStarted) {
            val initialNotification = buildNotification(
                threadTitle = controller.activeSession.value?.title ?: "Unscripted",
                phase = controller.uiState.value.phase,
                partialTranscript = controller.uiState.value.partialTranscript
            )
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            val started = runCatching {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    initialNotification,
                    serviceType
                )
            }.isSuccess

            if (!started) {
                stopServiceCleanly()
                return START_NOT_STICKY
            }

            isForegroundStarted = true
            acquireWakeLock()
            controller.setBackgroundServiceRunning(true)
            startObservingState()
        }

        when (action) {
            ACTION_START -> {
                val startListening = intent?.getBooleanExtra(EXTRA_START_LISTENING, false) == true
                if (startListening && controller.uiState.value.phase == VoicePhase.IDLE) {
                    controller.startListeningFromService()
                }
            }

            ACTION_TOGGLE_MIC -> {
                refreshWakeLock()
                controller.onMicButtonTapped(calledFromForegroundUi = false)
            }

            ACTION_INTERRUPT -> {
                controller.stopAllAudioAndStreams()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        releaseWakeLock()
        controller.setBackgroundServiceRunning(false)
        isForegroundStarted = false
        super.onDestroy()
    }

    private fun startObservingState() {
        observerJob?.cancel()
        observerJob = serviceScope.launch {
            combine(
                controller.activeSession,
                controller.uiState
            ) { session, ui ->
                Triple(
                    session?.title ?: "Unscripted",
                    ui.phase,
                    ui.partialTranscript
                )
            }.collect { (title, phase, partial) ->
                if (phase != VoicePhase.IDLE) {
                    refreshWakeLock()
                }
                runCatching {
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.notify(NOTIFICATION_ID, buildNotification(title, phase, partial))
                }
            }
        }
    }

    private fun stopServiceCleanly() {
        controller.setBackgroundServiceRunning(false)
        releaseWakeLock()
        if (isForegroundStarted) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForegroundStarted = false
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Hands-Free Voice Session",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Unscripted hands-free voice chat active in the background with quick controls."
            setShowBadge(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(
        threadTitle: String,
        phase: VoicePhase,
        partialTranscript: String
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPending = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleMicPending = serviceActionPendingIntent(ACTION_TOGGLE_MIC, 1)
        val interruptPending = serviceActionPendingIntent(ACTION_INTERRUPT, 2)
        val endSessionPending = serviceActionPendingIntent(ACTION_END_SESSION, 3)

        val statusText = when (phase) {
            VoicePhase.IDLE -> "Background hands-free ready — tap Listen"
            VoicePhase.LISTENING -> if (partialTranscript.isNotBlank()) {
                "Hearing: \"$partialTranscript\""
            } else {
                "Listening..."
            }
            VoicePhase.THINKING -> "Thinking (Fast ZDR)..."
            VoicePhase.SPEAKING -> "Speaking reply..."
        }

        val primaryLabel = when (phase) {
            VoicePhase.IDLE -> "Listen"
            VoicePhase.LISTENING -> "Pause"
            VoicePhase.THINKING, VoicePhase.SPEAKING -> "Barge-In"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_voice)
            .setContentTitle("Unscripted • $threadTitle")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppPending)
            .addAction(R.drawable.ic_stat_voice, primaryLabel, toggleMicPending)
            .addAction(android.R.drawable.ic_media_pause, "Stop", interruptPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "End", endSessionPending)
            .build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, VoiceSessionService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                setReferenceCounted(false)
            }
        }
        refreshWakeLock()
    }

    private fun refreshWakeLock() {
        runCatching {
            wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "unscripted_voice_session"
        private const val NOTIFICATION_ID = 4101
        private const val WAKELOCK_TAG = "Unscripted:VoiceSessionWakeLock"
        private const val WAKELOCK_TIMEOUT_MS = 2 * 60 * 60 * 1000L // 2 hours max per active session

        const val ACTION_START = "com.personal.allmodelsvoice.action.START"
        const val ACTION_TOGGLE_MIC = "com.personal.allmodelsvoice.action.TOGGLE_MIC"
        const val ACTION_INTERRUPT = "com.personal.allmodelsvoice.action.INTERRUPT"
        const val ACTION_END_SESSION = "com.personal.allmodelsvoice.action.END_SESSION"
        const val EXTRA_START_LISTENING = "extra_start_listening"

        fun start(context: Context, startListeningImmediately: Boolean = false) {
            val intent = Intent(context, VoiceSessionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_START_LISTENING, startListeningImmediately)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, VoiceSessionService::class.java).apply {
                action = ACTION_END_SESSION
            }
            runCatching {
                context.stopService(intent)
            }
        }
    }
}
