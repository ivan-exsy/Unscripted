package com.personal.allmodelsvoice.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Manages transient media audio focus so background navigation/music ducks smoothly
 * while Unscripted listens or speaks on the standard Media stream, and notifies
 * the controller if another app (e.g. a phone call) permanently takes audio focus.
 */
class VoiceAudioFocusHelper(
    context: Context,
    private val onPermanentFocusLoss: () -> Unit = {}
) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasFocus = false
                    onPermanentFocusLoss()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasFocus = false
                    val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
                    val isPhoneCall = mode == AudioManager.MODE_RINGTONE ||
                        mode == AudioManager.MODE_IN_CALL ||
                        mode == AudioManager.MODE_IN_COMMUNICATION
                    if (isPhoneCall) {
                        onPermanentFocusLoss()
                    }
                }
            }
        }
        .build()

    @Volatile
    private var hasFocus = false

    fun isMediaVolumeMuted(): Boolean {
        return runCatching {
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        }.getOrDefault(false)
    }

    fun requestFocus() {
        if (hasFocus) return
        val result = runCatching { audioManager.requestAudioFocus(focusRequest) }.getOrDefault(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        )
        hasFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun abandonFocus() {
        if (!hasFocus) return
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        hasFocus = false
    }
}
