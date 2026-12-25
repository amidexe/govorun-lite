// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import kotlin.math.abs

/** Distinguishes an early swipe from holding Space to move the cursor. */
internal class SpaceCursorGesture(densityDpi: Int) {
    private val motion = PrecisionCursorMotion(densityDpi / 160f)
    private var x = 0f
    private var y = 0f
    private var touchTime = 0L
    private var readyAt: Long? = null
    private var startedEarly = false
    private var motionStarted = false
    var startedAlongSpace = false
        private set
    var holding = false
        private set

    fun reset(x: Float, y: Float, eventTime: Long = 0L) {
        this.x = x
        this.y = y
        touchTime = eventTime
        readyAt = null
        startedEarly = false
        motionStarted = false
        startedAlongSpace = false
        holding = false
    }

    fun noteMotion(x: Float, y: Float, dx: Float, dy: Float, elapsed: Long, slop: Float) {
        if (abs(dx) >= 2 * slop && abs(dy) <= slop && isHorizontal(dx, dy)) startedAlongSpace = true
        if (elapsed >= HOLD_DELAY_MS) return
        this.x = x
        this.y = y
        // Tolerate thumb drift, while a slow horizontal swipe can still start before the hold.
        if (maxOf(abs(dx), abs(dy)) >= slop || abs(dx) >= slop * .8f && abs(dx) > abs(dy)) {
            startedEarly = true
            motionStarted = false
            holding = false
        }
    }

    fun hold(): Boolean {
        holding = !startedEarly
        if (holding && !motionStarted) {
            motionStarted = true
            motion.start(x, y, touchTime)
        }
        return holding
    }

    fun markReady(uptime: Long) { readyAt = uptime }

    // The editor can start late. Keep two frames at 60 Hz clear of a second
    // haptic from that actual transition, without delaying any cursor steps.
    fun canTick(eventTime: Long) = holding && readyAt?.let { eventTime - it >= 34L } == true

    fun acceptsSwipe(elapsed: Long): Boolean = startedEarly || elapsed < HOLD_DELAY_MS

    fun move(x: Float, y: Float, eventTime: Long): Int = if (holding) motion.move(x, y, eventTime) else 0

    // Android may batch several positions into one MOVE. Velocity must be based
    // on adjacent samples even when the first batch spans the hold threshold.
    inline fun historySteps(
        count: Int, downTime: Long, timeAt: (Int) -> Long, xAt: (Int) -> Float, yAt: (Int) -> Float,
    ): Int {
        var steps = 0
        for (i in 0 until count) {
            val t = timeAt(i)
            if (t - downTime >= HOLD_DELAY_MS) steps += move(xAt(i), yAt(i), t)
        }
        return steps
    }

    fun resumePrecisely(x: Float, y: Float, eventTime: Long) =
        motion.resumePrecisely(x, y, eventTime)

    companion object {
        const val HOLD_DELAY_MS = 200L
        fun isHorizontal(dx: Float, dy: Float) = abs(dy) <= .39f * abs(dx)
    }
}
