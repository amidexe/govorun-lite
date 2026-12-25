// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Compare the bends that were actually drawn with the internal letters of
 * a spelling. All coordinates here are in key pitches, relative to the
 * keyboard. This short representation never replaces the original stroke.
 */
internal class SwipeBends private constructor(private val keys: FloatArray) {
    companion object {
        // Match the native route search, with a small time component for pauses.
        private const val N = 32
        private const val RADIUS = 4
        private const val MAX_LETTERS = 20

        fun measure(keys: FloatArray, trace: FloatArray): SwipeBends? {
            if (keys.size != GestureInput.ALPHABET.length * 2 || trace.size !in 9..8193 * 3 ||
                trace.size % 3 != 0) return null
            return SwipeBends(keys).takeIf { it.sample(trace) }
        }

        private fun length(x: Double, y: Double) = sqrt(x * x + y * y)
    }

    private val x = DoubleArray(N)
    private val y = DoubleArray(N)
    private val inX = DoubleArray(N)
    private val inY = DoubleArray(N)
    private val outX = DoubleArray(N)
    private val outY = DoubleArray(N)
    private val turn = DoubleArray(N)
    private var observed = 0.0

    // Scratch storage shared across at most six spellings for this gesture.
    private val px = DoubleArray(MAX_LETTERS)
    private val py = DoubleArray(MAX_LETTERS)
    private val arc = DoubleArray(MAX_LETTERS)
    private val nearest = DoubleArray(N)

    private fun sample(trace: FloatArray): Boolean {
        var total = 0.0
        for (i in 3 until trace.size step 3) {
            total += length((trace[i] - trace[i - 3]).toDouble(), (trace[i + 1] - trace[i - 2]).toDouble())
        }
        val duration = (trace.last() - trace[2]).toDouble()
        if (!total.isFinite() || total <= 0.0 || !duration.isFinite() || duration <= 0.0) return false
        var distance = 0.0
        var prev = 0.0
        var j = 0
        for (i in 3 until trace.size step 3) {
            val dx = (trace[i] - trace[i - 3]).toDouble()
            val dy = (trace[i + 1] - trace[i - 2]).toDouble()
            distance += length(dx, dy)
            val now = (N - 1) * (.77 * distance / total + .23 * (trace[i + 2] - trace[2]) / duration)
            if (!now.isFinite() || now < prev) return false
            while (j < N - 1 && j <= now) {
                val t = (j - prev) / max(1e-8, now - prev)
                x[j] = trace[i - 3] + t * dx
                y[j] = trace[i - 2] + t * dy
                j++
            }
            prev = now
        }
        if (j != N - 1) return false
        x[j] = trace[trace.size - 3].toDouble()
        y[j] = trace[trace.size - 2].toDouble()
        for (i in 1 until N - 1) {
            val left = max(0, i - RADIUS)
            val right = min(N - 1, i + RADIUS)
            val prevLength = max(.03, length(x[i] - x[left], y[i] - y[left]))
            val nextLength = max(.03, length(x[right] - x[i], y[right] - y[i]))
            inX[i] = (x[i] - x[left]) / prevLength
            inY[i] = (y[i] - y[left]) / prevLength
            outX[i] = (x[right] - x[i]) / nextLength
            outY[i] = (y[right] - y[i]) / nextLength
            turn[i] = max(0.0, 1 - inX[i] * outX[i] - inY[i] * outY[i])
            observed += turn[i]
        }
        observed /= 2 * RADIUS
        return true
    }

    /** Let a thumb reach inwards, then carry on a little past the target.
     * A vertical miss crosses rows sooner than an equal horizontal miss. */
    private fun contact(last: Boolean, i: Int, next: Int): Double {
        val j = if (last) N - 1 else 0
        val vx = px[next] - px[i]
        val vy = py[next] - py[i]
        val reach = if (last) .45 else .30
        val slide = reach / max(.03, length(vx, vy))
        val hx = x[j] - px[i] + .15 * (px[i] - 5.0) + slide * vx
        val dy = y[j] - py[i]
        val hy = 1.5 * (dy + .5 * slide * vy)
        val off = min(2.0, hx * hx + hy * hy)
        // The finger has less time to settle on release.
        return if (last) off - dy else 2 * off - .5 * dy
    }

    fun cost(word: String): Double {
        var count = 0
        var previous = -1
        for (c in WordIndex.fold(word)) {
            val id = GestureInput.ALPHABET.indexOf(c)
            if (id < 0) return Double.NaN
            // A repeated key does not require another bend. The spelling
            // and its CTC score still distinguish the two alternatives.
            if (id == previous) continue
            if (count == MAX_LETTERS) return Double.NaN
            previous = id
            px[count] = keys[2 * id].toDouble()
            py[count] = keys[2 * id + 1].toDouble()
            if (count > 0) {
                arc[count] = arc[count - 1] + length(px[count] - px[count - 1], py[count] - py[count - 1])
            }
            count++
        }
        val end = count - 1
        if (end < 1 || arc[end] <= 0.0) return Double.NaN
        val contacts = contact(false, 0, 1) + contact(true, end, end - 1)
        nearest.fill(4.0)
        var expected = 0.0
        for (j in 1 until end) {
            val left = arc[j] - arc[j - 1]
            val right = arc[j + 1] - arc[j]
            if (min(left, right) < .03) return Double.NaN
            val ax = (px[j] - px[j - 1]) / left
            val ay = (py[j] - py[j - 1]) / left
            val bx = (px[j + 1] - px[j]) / right
            val by = (py[j + 1] - py[j]) / right
            expected += 1 - ax * bx - ay * by

            // A cut corner lies inside the turn. Use a little of the
            // shorter leg, and a soft timing window to distinguish loops.
            val cut = min(.3, .2 * min(left, right))
            val cx = px[j] + cut * (bx - ax)
            val cy = py[j] + cut * (by - ay)
            val at = .7 * arc[j] / arc[end] + .3 * j / end
            for (i in 1 until N - 1) {
                val dt = i.toDouble() / (N - 1) - at
                val dx = x[i] - cx
                val dy = y[i] - cy
                val d = dx * dx + 1.6 * dy * dy + 24 * dt * dt
                if (d >= nearest[i]) continue
                val heading = 2 - ax * inX[i] - ay * inY[i] - bx * outX[i] - by * outY[i]
                nearest[i] = min(nearest[i], d + .5 * max(0.0, heading))
            }
        }
        // Unexplained changes of direction and extra predicted bends
        // are separate errors. Straight stretches add no bend penalty.
        var missing = 0.0
        for (i in 1 until N - 1) missing += turn[i] * sqrt(nearest[i])
        return contacts + missing / RADIUS + max(0.0, expected - observed)
    }
}
