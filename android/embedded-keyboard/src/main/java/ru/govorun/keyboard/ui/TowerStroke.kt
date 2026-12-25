// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import kotlin.math.hypot

/** Game credit only, after the keyboard has already reported its independent
 * result. Resample along the path so slowing down never improves the score. */
internal object TowerStroke {
    private const val N = 48

    private class Path(size: Int, xAt: (Int) -> Double, yAt: (Int) -> Double) {
        val x = DoubleArray(N)
        val y = DoubleArray(N)
        val dx = DoubleArray(N)
        val dy = DoubleArray(N)
        val length: Double

        init {
            val arc = DoubleArray(size)
            for (i in 1 until size) {
                arc[i] = arc[i-1] + hypot(xAt(i) - xAt(i-1), yAt(i) - yAt(i-1))
            }
            length = arc.last()
            var j = 1
            for (i in 0 until N) {
                val at = length * i / (N-1)
                while (j < size - 1 && arc[j] < at) j++
                val part = (at - arc[j-1]) / (arc[j] - arc[j-1]).coerceAtLeast(.000001)
                x[i] = xAt(j-1) + part * (xAt(j) - xAt(j-1))
                y[i] = yAt(j-1) + part * (yAt(j) - yAt(j-1))
            }
            for (i in 0 until N) {
                val first = maxOf(0, i-1)
                val last = minOf(N-1, i+1)
                val a = x[last] - x[first]
                val b = y[last] - y[first]
                val scale = hypot(a, b).coerceAtLeast(.000001)
                dx[i] = a / scale
                dy[i] = b / scale
            }
        }
    }

    fun matches(route: List<Pair<Double,Double>>, points: List<TrainingPoint>): Boolean {
        if (route.size !in 8..15 || points.size !in 8..MAX_RECORDING_POINTS) return false
        val expected = Path(route.size, { route[it].first/97.0 }, { route[it].second/154.0 })
        val actual = Path(points.size, { points[it].x/9700.0 }, { points[it].y/15400.0 })
        if (expected.length < 6 || actual.length / expected.length !in .6..1.31) return false

        // Align the ordered curves. Neither may skip a stretch, leave the
        // corridor or end on a different part of the keyboard.
        var last = DoubleArray(N+1) { Double.POSITIVE_INFINITY }
        var next = last.copyOf()
        last[0] = 0.0
        for (i in 0 until N) {
            next.fill(Double.POSITIVE_INFINITY)
            for (j in maxOf(0, i-10)..minOf(N-1, i+10)) {
                val dx = actual.x[i] - expected.x[j]
                val dy = actual.y[i] - expected.y[j]
                val gap = dx*dx + dy*dy
                val endpoint = i == j && (i == 0 || i == N-1)
                if (gap > 4.0 || endpoint && gap > 1.85) continue
                val turn = 1.0 - actual.dx[i]*expected.dx[j] - actual.dy[i]*expected.dy[j]
                next[j+1] = gap + .45*turn + minOf(last[j], minOf(last[j+1], next[j]) + .12)
            }
            val swap = last
            last = next
            next = swap
        }
        return last[N] <= .60*N
    }
}
