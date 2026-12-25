// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

/** A MOVE can arrive just behind the previous MOVE in event time.
 * Copy once for the worker. Keep the start and release fixed and use a
 * stable sort only on an inversion, preserving every sample and time tie. */
internal fun List<TracePoint>.swipeSnapshot(released: Boolean): List<TracePoint> {
    val points = ArrayList(this)
    val end = if (released) points.lastIndex else points.size
    for (i in 2 until end) {
        if (points[i].time < points[i - 1].time) {
            points.subList(1, end).sortBy { it.time }
            break
        }
    }
    return points
}
