// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.swipecore

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Restore some of the bend lost when rounding a corner. Only called for
 * uncertain long gestures. Endpoints, timestamps and original samples stay intact. */
internal object SwipeTurns {
    private const val WIDTH_MS = 40
    private val weights = DoubleArray(4 * WIDTH_MS + 1) { exp(-0.5 * it * it / (WIDTH_MS * WIDTH_MS)) }

    fun sharpen(x: DoubleArray, y: DoubleArray, time: DoubleArray, dx: Double, dy: Double): Pair<DoubleArray, DoubleArray> {
        val xx = x.copyOf()
        val yy = y.copyOf()
        val radius = weights.lastIndex
        var left = 0
        for (i in 1 until time.lastIndex) {
            val t = time[i]
            while (t - time[left] > radius) left++
            var sum = 0.0
            var mx = 0.0
            var my = 0.0
            for (j in left..time.lastIndex) {
                if (time[j] - t > radius) break
                val weight = weights[kotlin.math.abs(t - time[j]).roundToInt()]
                sum += weight
                mx += weight * x[j]
                my += weight * y[j]
            }
            val rx = x[i] - mx / sum
            val ry = y[i] - my / sum
            val size = hypot(rx / dx, ry / dy).coerceAtLeast(.001)
            val ramp = minOf(t - time.first(), time.last() - t) / (.8 * WIDTH_MS)
            val scale = minOf(.8, .78 / size) * minOf(1.0, ramp)
            xx[i] += scale * rx
            yy[i] += scale * ry
        }
        return xx to yy
    }
}
