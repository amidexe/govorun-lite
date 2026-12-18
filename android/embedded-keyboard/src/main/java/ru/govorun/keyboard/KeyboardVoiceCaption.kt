// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.View

/** A busy label is shown only after a wait. Listening is announced as soon as capture is ready. */
class KeyboardVoiceCaption(
    private val changed: () -> Unit,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { changed() }
    private var phaseStartedAt = 0L
    private var previousPhase = VoicePhase.READY

    fun text(phase: VoicePhase, cancelling: Boolean, recovery: Boolean, processingDelayMs: Long? = null): String {
        handler.removeCallbacks(tick)
        val now = clock()
        if (previousPhase != phase) {
            phaseStartedAt = now
            previousPhase = phase
        }
        if (cancelling) return ""
        if (phase == VoicePhase.CONNECTING || phase == VoicePhase.PROCESSING) {
            val elapsed = (now - phaseStartedAt).coerceAtLeast(0)
            val delay = if (phase == VoicePhase.PROCESSING) processingDelayMs ?: PROCESSING_DELAY_MS else CONNECTING_DELAY_MS
            if (elapsed < delay) {
                handler.postDelayed(tick, delay - elapsed)
                return ""
            }
            return if (phase == VoicePhase.CONNECTING) "Готовлю запись…" else "Обрабатываю…"
        }
        return when {
            phase == VoicePhase.LISTENING -> "Говорите"
            recovery -> "Вернуть текст"
            else -> ""
        }
    }
    fun detach() { handler.removeCallbacks(tick) }

    private companion object {
        const val CONNECTING_DELAY_MS = 800L
        const val PROCESSING_DELAY_MS = 1_300L
    }
}

internal fun voiceAccessibilityStatus(previous: VoicePhase, phase: VoicePhase, status: String, current: String?): String? =
    when (phase) {
        VoicePhase.CONNECTING -> null
        VoicePhase.LISTENING -> "Говорите"
        VoicePhase.PROCESSING -> "Обрабатываю запись"
        VoicePhase.ERROR -> status
        VoicePhase.READY -> when (previous) {
            VoicePhase.READY -> current
            VoicePhase.ERROR -> null
            else -> if (status == "Готово") "Диктовка завершена" else status
        }
    }

internal fun View.setLiveVoiceStatus(status: String?) {
    if (TextUtils.equals(stateDescription, status)) return
    accessibilityLiveRegion = if (status == null) View.ACCESSIBILITY_LIVE_REGION_NONE else View.ACCESSIBILITY_LIVE_REGION_POLITE
    stateDescription = status
}
