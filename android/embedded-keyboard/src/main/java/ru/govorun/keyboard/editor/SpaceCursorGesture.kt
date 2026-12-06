// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import kotlin.math.abs
import kotlin.math.roundToInt

internal class SpaceCursorGesture(stableDensityDpi: Int) {
    // Cursor travel stays constant when the user resizes the layout or changes display scaling.
    val cellPixels = (13f * stableDensityDpi / 160f).roundToInt().coerceAtLeast(1).toFloat()
    private val aboveSpacePixels = 24f * stableDensityDpi / 160f
    var holdDelayMs = 0L
        private set
    private var lastCell = 0
    private var motionStartedBeforeHold: Boolean? = null
    private var holdHintVisible = false
    val holding get() = motionStartedBeforeHold == false || motionStartedBeforeHold == null && holdHintVisible

    fun showHoldHint(): Boolean {
        if (holdDelayMs == 0L || motionStartedBeforeHold != null) return false
        // Motion events can arrive in batches after the timer. Classify them by their original timestamps.
        holdHintVisible = true
        return true
    }

    fun startedBeforeHold(dx: Float, dy: Float, slop: Float, elapsed: Long): Boolean? {
        if (holdDelayMs == 0L) return true
        if (motionStartedBeforeHold == null) {
            val moved = maxOf(abs(dx), abs(dy)) >= slop
            val startedHorizontally = abs(dx) >= slop / 2f && abs(dx) > abs(dy)
            // A swipe is classified by its early motion. Later speed and touch jitter do not switch modes.
            if (elapsed < holdDelayMs && (moved || startedHorizontally)) motionStartedBeforeHold = true
            if (elapsed >= holdDelayMs && moved) motionStartedBeforeHold = false
        }
        return motionStartedBeforeHold
    }

    fun consumesTap(elapsed: Long): Boolean =
        elapsed >= holdDelayMs && holdHintVisible && motionStartedBeforeHold != true

    fun reset(delayMs: Long) {
        holdDelayMs = delayMs
        lastCell = 0
        motionStartedBeforeHold = null
        holdHintVisible = false
    }

    fun aboveTrackingArea(y: Float, spaceTop: Float, tracking: Boolean): Boolean =
        y < (if (tracking) 0f else spaceTop) - aboveSpacePixels

    fun offset(dx: Float): Int? {
        val cell = (dx / cellPixels).toInt()
        if (cell == lastCell) return null
        lastCell = cell
        return cell
    }

    companion object {
        const val HOLD_DELAY_MS = 200L
        const val TYPING_GUARD_MS = 150L
        fun isHorizontal(dx: Float, dy: Float) = abs(dy) <= .39f * abs(dx)
    }
}
