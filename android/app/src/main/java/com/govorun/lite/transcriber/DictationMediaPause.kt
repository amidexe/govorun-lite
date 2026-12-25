package com.govorun.lite.transcriber

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.os.Build
import android.media.AudioManager
import com.govorun.lite.util.MicrophonePrefs
import kotlinx.coroutines.Job

/** Own focus only while capturing audio. The player alone decides whether to resume. */
internal object DictationMediaPause {
    // A grant, a muted player and an inactive player are different states.
    fun playbackActive(audio: AudioManager): Boolean = runCatching {
        audio.isMusicActive || audio.activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
        }
    }.getOrDefault(true)

    fun bluetoothOutput(audio: AudioManager): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return runCatching {
            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val outputs = audio.getAudioDevicesForAttributes(media)
            outputs.isEmpty() || outputs.any {
                isBluetoothMicrophone(it.type) || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER || it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
            }
        }.getOrDefault(true)
    }

    /** True only when an active player was asked to pause and focus was granted. */
    fun begin(context: Context, capture: Job): Boolean {
        if (!capture.isActive || !MicrophonePrefs.pauseMedia(context)) return false
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            if (audio.mode != AudioManager.MODE_NORMAL) return false
            if (!audio.isMusicActive) return false
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                // A distinct listener identifies the request, even across a quick restart.
                .setOnAudioFocusChangeListener(object : AudioManager.OnAudioFocusChangeListener {
                    override fun onAudioFocusChange(change: Int) = Unit
                })
                .build()
            hold(capture,
                request = { audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED },
                release = { audio.abandonAudioFocusRequest(request) })
        }.getOrDefault(false)
    }

    internal fun hold(capture: Job, request: () -> Boolean, release: () -> Unit): Boolean {
        if (!capture.isActive || !request()) return false
        capture.invokeOnCompletion { runCatching { release() } }
        return true
    }
}
