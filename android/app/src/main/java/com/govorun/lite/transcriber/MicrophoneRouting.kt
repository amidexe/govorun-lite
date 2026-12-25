package com.govorun.lite.transcriber

import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.govorun.lite.model.settings.MicrophoneMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** A gesture may be cancelled. Never change the Bluetooth route on pointer-down. */
internal class MicrophoneStart(target: MicrophoneDevice?) {
    private val focus = if (isBluetoothMicrophone(target?.type)) CompletableDeferred<Boolean>() else null

    fun confirm(focusGranted: Boolean) { focus?.complete(focusGranted) }

    suspend fun beforeCapture(route: MicrophoneRouting) {
        val granted = focus?.await() ?: return
        if (granted) route.awaitPause()
    }
}

/** Per recording. A player that ignores focus must never be moved onto the call profile. */
internal class MicrophoneRouting(
    mode: MicrophoneMode,
    private val bluetoothOutput: () -> Boolean = { true },
    private val playing: () -> Boolean,
) {
    val headset = mode == MicrophoneMode.HEADSET
    @Volatile var protectPlayback = false
        private set

    // Focus is asynchronous. Require two quiet samples after a pause request. Only the
    // capture worker waits, and only if music was playing when dictation was confirmed.
    suspend fun awaitPause(wait: suspend () -> Unit = { delay(25) }) {
        var quiet = false
        repeat(11) { sample ->
            if (sample > 0) wait()
            val idle = !playing()
            if (sample == 0 && !idle && !bluetoothOutput()) return
            if (idle && quiet) return
            quiet = idle
        }
        protectPlayback = true
    }

    /** Recheck immediately before a request, including handoffs and reconnects. */
    fun allowInput(type: Int): Boolean {
        if (!isBluetoothMicrophone(type)) return true
        if (!headset || protectPlayback) return false
        if (playing() && bluetoothOutput()) protectPlayback = true
        return !protectPlayback
    }

    fun directInput(type: Int, audioMode: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> false
        AudioDeviceInfo.TYPE_BLE_HEADSET -> headset && !protectPlayback && audioMode == AudioManager.MODE_NORMAL
        else -> MicrophoneChoice.usable(type, audioMode) && (headset || type == AudioDeviceInfo.TYPE_BUILTIN_MIC)
    }

    fun communication(type: Int, hasDirectBle: Boolean, owned: Boolean = false): Boolean {
        if (!headset || protectPlayback) return false
        return when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            AudioDeviceInfo.TYPE_BLE_HEADSET -> owned || !hasDirectBle
            else -> false
        }
    }
}
