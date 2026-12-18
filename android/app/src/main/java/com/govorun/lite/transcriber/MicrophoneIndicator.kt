package com.govorun.lite.transcriber

import android.media.AudioDeviceInfo
import kotlinx.coroutines.channels.Channel

/** One consumer per dictation (keyboard or overlay). No device names in settings or logs. */
internal class MicrophoneIndicator {
    private val changes = Channel<String>(Channel.CONFLATED)
    private var last: MicrophoneDevice? = null
    private var hadAlternative = false

    companion object {
        fun external(type: Int) = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
            (type != AudioDeviceInfo.TYPE_BUILTIN_MIC && MicrophoneChoice.priority(type) != null)
    }

    fun connected() { hadAlternative = true }

    // Only called after a successful read on the verified route.
    fun verified(device: MicrophoneDevice, name: () -> CharSequence?) {
        if (last == device) return
        last = device
        if (device.phone) {
            if (hadAlternative) changes.trySend("Микрофон телефона")
            return
        }
        hadAlternative = true
        val fallback = when (device.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Проводная гарнитура"
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            else -> "Bluetooth"
        }
        val text = runCatching { name()?.toString() }.getOrNull().orEmpty()
            .replace(Regex("[\\p{Cc}\\p{Cf}]+"), " ").trim().ifBlank { fallback }
        val label = if (text.codePointCount(0, text.length) <= 32) text
            else text.substring(0, text.offsetByCodePoints(0, 31)) + "…"
        changes.trySend("Микрофон · $label")
    }

    suspend fun observe(show: (String) -> Unit) {
        for (message in changes) show(message)
    }

    fun close() { changes.close() }
}
