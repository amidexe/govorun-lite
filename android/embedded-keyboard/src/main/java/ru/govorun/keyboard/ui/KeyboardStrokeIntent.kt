// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.TracePoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** A finger can slide off its key as it lifts during a run of taps.
 * Never discard the trace. A bend, return, pause or sustained motion
 * immediately gives it back to the swipe recognizer. */
internal object KeyboardStrokeIntent {
    fun inTapRun(letters: Int, previousDown: Long?, down: Long, timeout: Int): Boolean =
        letters >= 2 && previousDown != null && down - previousDown in 0L until 2L * timeout

    // Two close keys may have less than a full pitch between the touches.
    // Accept only a sustained traversal, never a jump at lift-off.
    fun shortTraversal(
        points: List<TracePoint>, width: Int, gridHeight: Float, keyWidth: Float, keyHeight: Float,
        dx: Float, dy: Float, elapsed: Long, timeout: Int, slop: Float,
    ): Boolean {
        if (elapsed < timeout || points.size < 3) return false
        val pitch = hypot(dx / keyWidth, dy / keyHeight)
        val length = hypot(dx, dy)
        if (pitch < .54f || pitch > .72f || length < 2 * slop) return false
        val start = points.first()
        var departed = Double.NaN
        var furthest = 0.0
        for (i in 1 until points.size) {
            val p = points[i]
            val x = (p.x - start.x) * width
            val y = (p.y - start.y) * gridHeight
            val along = (x * dx + y * dy) / length
            if (abs(x * dy - y * dx) > slop * length ||
                along < furthest - slop || along > length + slop) return false
            if (departed.isNaN() && along >= slop * .5) departed = p.time
            furthest = maxOf(furthest, along)
        }
        return points.last().time - departed >= timeout / 2 && furthest >= length - slop * .5
    }

    fun lifting(
        points: List<TracePoint>, width: Int, gridHeight: Float, keyWidth: Float, keyHeight: Float,
        dx: Float, dy: Float, elapsed: Long, timeout: Int, slop: Float,
    ): Boolean {
        if (elapsed < 0 || elapsed >= timeout || points.isEmpty()) return false
        // Bound the motion in key units, independently of display density.
        if (hypot(dx / keyWidth, dy / keyHeight) > 3.5f) return false
        val length = hypot(dx, dy)
        if (length <= slop) return false
        val origin = points[0]
        val tolerance = min(slop, min(keyWidth, keyHeight) * .22f)
        var furthest = 0.0
        for (i in 1 until points.size) {
            val p = points[i]
            val x = (p.x - origin.x) * width
            val y = (p.y - origin.y) * gridHeight
            val along = (x * dx + y * dy) / length
            if (abs(x * dy - y * dx) > tolerance * length ||
                along < furthest - tolerance || along > length + tolerance) return false
            if (along <= slop && p.time - origin.time >= timeout / 2) return false
            furthest = maxOf(furthest, along)
        }
        return true
    }
}
