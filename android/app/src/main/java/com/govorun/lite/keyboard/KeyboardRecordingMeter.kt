package com.govorun.lite.keyboard

import kotlin.math.abs

/** One IPC sample per change, including source handoffs during silence. */
internal class KeyboardRecordingMeter(private val send: (Float, Boolean) -> Unit) {
    private var previous = -1f
    private var bluetooth = false

    fun sample(level: Float, bluetoothInput: Boolean) {
        if (bluetooth != bluetoothInput || abs(level - previous) >= .02f || level == 0f && previous != 0f) {
            send(level, bluetoothInput)
            previous = level
            bluetooth = bluetoothInput
        }
    }
}
