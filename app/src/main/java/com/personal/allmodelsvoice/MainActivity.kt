package com.personal.allmodelsvoice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.personal.allmodelsvoice.ui.VoiceChatScreen
import com.personal.allmodelsvoice.ui.VoiceChatViewModel
import com.personal.allmodelsvoice.ui.theme.AllModelsVoiceTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VoiceChatViewModel by viewModels()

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            AllModelsVoiceTheme {
                VoiceChatScreen(
                    viewModel = viewModel,
                    onRequestMicAndToggle = { ensureMicPermissionThenToggle() },
                    onOpenSystemTtsSettings = { openAndroidTtsSettings() },
                    onOpenUrl = { url -> openExternalUrl(url) }
                )
            }
        }
    }

    private fun ensureMicPermissionThenToggle() {
        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasPermission) {
            viewModel.onMicButtonTapped()
        } else {
            requestMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
