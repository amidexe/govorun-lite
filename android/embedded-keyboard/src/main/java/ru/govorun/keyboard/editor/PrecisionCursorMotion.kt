// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import kotlin.math.abs

/** Distance accrues a fraction of a cursor step. A reversal clears the unspent fraction. */
internal class PrecisionCursorMotion(private val density: Float) {
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastTime = 0L
    private var direction = 0
    private var fraction = 0.0
    private var precise = false

    fun start(x: Float, y: Float, eventTime: Long) {
        startX = x / density
        startY = y / density
        lastX = startX
        lastY = startY
        lastTime = eventTime
        direction = 0
        fraction = 0.0
        precise = false
    }

    fun resumePrecisely(x: Float, y: Float, eventTime: Long) {
        start(x, y, eventTime)
        precise = true
    }

    fun move(x: Float, y: Float, eventTime: Long): Int {
        val currentX = x / density
        val currentY = y / density
        val first = direction == 0 && !precise
        val dx = currentX - if (first) startX else lastX
        val dy = currentY - if (first) startY else lastY
        val distance = abs(dx).toDouble()
        val velocity = abs(currentX - lastX).toDouble() / (eventTime - lastTime).coerceAtLeast(1L)
        lastX = currentX
        lastY = currentY
        lastTime = eventTime
        if (dx == 0f || abs(dy) > HORIZONTAL_SLOPE * distance ||
            first && distance <= FIRST_STEP_SLOP_DP) return 0

        val next = if (dx < 0f) -1 else 1
        if (!first && next != direction) fraction = 0.0
        direction = next

        val travel = if (first) distance - FIRST_STEP_SLOP_DP else distance
        val fast = if (precise) 0.0 else ((velocity - SLOW_SPEED) / (FAST_SPEED - SLOW_SPEED)).coerceIn(0.0, 1.0)
        fraction += travel * ((1 - fast) / SLOW_UNIT_DP + fast / FAST_UNIT_DP)
        val steps = fraction.toInt()
        fraction -= steps
        return next * (steps + if (first) 1 else 0)
    }

    private companion object {
        const val FIRST_STEP_SLOP_DP = 16.0
        const val HORIZONTAL_SLOPE = .4142
        const val SLOW_SPEED = .16
        const val FAST_SPEED = .55
        const val SLOW_UNIT_DP = 12.0
        const val FAST_UNIT_DP = 4.0 // Former 200% preset.
    }
}
