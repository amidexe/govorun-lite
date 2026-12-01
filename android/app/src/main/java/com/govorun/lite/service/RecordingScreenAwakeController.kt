package com.govorun.lite.service

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.govorun.lite.util.Prefs

/**
 * Keeps the display awake while dictation needs it.
 *
 * The screen WakeLock backs up FLAG_KEEP_SCREEN_ON for the overlay and the IME window.
 */
internal class RecordingScreenAwakeController(context: Context) {
    private val powerManager =
        context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var wakeLock: PowerManager.WakeLock? = null

    fun setActive(active: Boolean) {
        if (active) acquire() else release()
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun acquire() {
        val lock = wakeLock ?: powerManager.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
            "govorun:active-dictation",
        ).apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        if (!lock.isHeld) lock.acquire()
    }

    fun release() {
        wakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wakeLock = null
    }
}

internal fun shouldKeepDictationScreenOn(
    context: Context,
    recording: Boolean,
    processing: Boolean,
    speechActive: Boolean,
): Boolean = processing || (recording && (speechActive || Prefs.isKeepScreenOnEnabled(context)))

/** Carries the VAD screen override across short breaks between phrases. Main thread only. */
internal class RecordingSpeechGrace(private val onChange: (Boolean) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { onChange(false) }

    fun onSpeechActive(active: Boolean) {
        handler.removeCallbacks(expire)
        if (active) onChange(true) else handler.postDelayed(expire, 5_000L)
    }

    fun reset() {
        handler.removeCallbacks(expire)
        onChange(false)
    }
}
