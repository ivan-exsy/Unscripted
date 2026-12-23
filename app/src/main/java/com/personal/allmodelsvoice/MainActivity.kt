package com.personal.allmodelsvoice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.personal.allmodelsvoice.data.CrashReporter
import com.personal.allmodelsvoice.ui.VoiceChatScreen
import com.personal.allmodelsvoice.ui.VoiceChatViewModel
import com.personal.allmodelsvoice.ui.theme.AllModelsVoiceTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VoiceChatViewModel by viewModels()

    private var pendingStartListeningAfterBgEnable = false

    private val requestMicPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.onMicButtonTapped()
        } else {
            Toast.makeText(
                this,
                "Microphone permission is needed for voice chat.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val requestBackgroundPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

        if (micGranted) {
            viewModel.startBackgroundSession(
                startListeningImmediately = pendingStartListeningAfterBgEnable
            )
        } else {
            viewModel.setBackgroundHandsFreePreference(false)
            Toast.makeText(
                this,
                "Microphone permission is required for Background Hands-Free mode.",
                Toast.LENGTH_LONG
            ).show()
        }
        pendingStartListeningAfterBgEnable = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC

        CrashReporter.consumeLastCrash(this)?.let { crash ->
            viewModel.reportDiagnosticError("Previous crash detected:\n$crash")
        }

        setContent {
            AllModelsVoiceTheme {
                VoiceChatScreen(
                    viewModel = viewModel,
                    onRequestMicAndToggle = { ensureMicPermissionThenToggle() },
                    onToggleBackgroundHandsFree = { enable -> handleBackgroundHandsFreeToggle(enable) },
                    onCloseChat = { handleCloseChat() },
                    onOpenSystemTtsSettings = { openAndroidTtsSettings() },
                    onOpenBatterySettings = { openBatterySettings() },
                    onOpenUrl = { url -> openExternalUrl(url) }
                )
            }
        }
    }

    private fun handleCloseChat() {
        viewModel.closeCurrentChat(
            onAlreadyEmpty = {
                if (viewModel.uiState.value.backgroundSessionActive) {
                    moveTaskToBack(true)
                } else {
                    finish()
                }
            }
        )
    }

    private fun ensureMicPermissionThenToggle() {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasMic) {
            viewModel.onMicButtonTapped()
        } else {
            requestMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun handleBackgroundHandsFreeToggle(enable: Boolean) {
        if (!enable) {
            viewModel.stopBackgroundSession()
            return
        }

        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isEmpty()) {
            viewModel.startBackgroundSession(startListeningImmediately = false)
        } else {
            pendingStartListeningAfterBgEnable = false
            requestBackgroundPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private fun openAndroidTtsSettings() {
        val intent = Intent("com.android.settings.TTS_SETTINGS").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            startActivity(intent)
        }.onFailure {
            Toast.makeText(
                this,
                "Open Android Settings > Accessibility > Text-to-speech output.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openBatterySettings() {
        val appDetailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            startActivity(appDetailsIntent)
        }.onFailure {
            Toast.makeText(
                this,
                "Open Android Settings > Apps > Unscripted > Battery > Unrestricted.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openExternalUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            startActivity(intent)
        }.onFailure {
            Toast.makeText(
                this,
                "Unable to open $url",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
