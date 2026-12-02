// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal class SpaceCursorGesture(stableDensityDpi: Int) {
    // Cursor travel stays constant when the user resizes the layout or changes display scaling.
    val cellPixels = (18f * stableDensityDpi / 160f).roundToInt().coerceAtLeast(1).toFloat()
    private val aboveSpacePixels = 24f * stableDensityDpi / 160f
    private var lastCell = 0
    private var lastStepTime: Long? = null

    fun reset() {
        lastCell = 0
        lastStepTime = null
    }

    fun aboveTrackingArea(y: Float, spaceTop: Float, tracking: Boolean): Boolean =
        y < (if (tracking) 0f else spaceTop) - aboveSpacePixels

    fun move(dx: Float, time: Long): Int {
        val cell = (dx / cellPixels).toInt()
        val change = cell - lastCell
        if (change == 0) return 0
        val accelerated = lastStepTime?.let { time - it in 0L until ACCELERATION_MS } == true
        lastCell = cell
        lastStepTime = time
        return change + if (accelerated) change.sign else 0
    }

    companion object {
        const val START_DELAY_MS = 200L
        const val LANGUAGE_HOLD_MS = 500
        const val TYPING_GUARD_MS = 150L
        private const val ACCELERATION_MS = 100L
        fun isHorizontal(dx: Float, dy: Float) = abs(dy) <= .39f * abs(dx)
    }
}
