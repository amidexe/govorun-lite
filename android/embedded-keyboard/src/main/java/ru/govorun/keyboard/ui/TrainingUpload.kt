// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

internal const val MAX_UPLOAD_POINTS = 480

/** Only the queued copy has a wire limit. Recognition and game credit use
 * the whole stroke, including all historical samples from a fast panel. */
internal fun GameSample.uploadPoints(limit: Int = MAX_UPLOAD_POINTS): List<TrainingPoint> {
    if (points.size <= limit) return points
    require(mode == TrainingMode.SWIPE && limit in 4..MAX_UPLOAD_POINTS)

    // Keep the original neighbours used by GestureInput.prepare (60 Hz
    // followed by 64 samples). At most 64 * 2 * 2 indices are needed.
    // For simultaneous events the model uses the last position.
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    keep[points.indexOfFirst { it.ms > 0 }] = true
    keep[points.indexOfFirst { it.x != points[0].x || it.y != points[0].y }] = true
    // Several attempts share one packet. If the interpolation anchors
    // don't all fit, distribute the spare slots along the full stroke.
    val anchors = keep.copyOf()
    val duration = points.last().ms
    val frames = Math.rint(duration / (1000.0 / 60.0)).toInt().coerceAtLeast(1)
    val used = BooleanArray(frames + 1)
    for (i in 0..63) {
        val first = minOf(frames - 1, frames * i / 63)
        used[first] = true
        used[first + 1] = true
    }
    var left = 0
    for (i in used.indices) {
        if (!used[i]) continue
        val instant = duration.toDouble() * i / frames
        while (left < points.lastIndex && points[left + 1].ms <= instant) left++
        keep[left] = true
        if (points[left].ms < instant) {
            var right = left + 1
            while (right < points.lastIndex && points[right + 1].ms == points[right].ms) right++
            keep[right] = true
        }
    }

    // Spread the remaining budget across real events. Do not invent
    // positions, change timestamps or truncate the end of the swipe.
    if (keep.count { it } > limit) anchors.copyInto(keep)
    val reserved = keep.count { it }
    val available = points.size - reserved
    var carry = available / 2
    val result = ArrayList<TrainingPoint>(limit)
    for (i in points.indices) {
        if (!keep[i]) {
            carry += limit - reserved
            if (carry < available) continue
            carry -= available
        }
        result.add(points[i])
    }
    return result
}
