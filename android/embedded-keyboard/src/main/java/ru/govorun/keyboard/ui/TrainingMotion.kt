// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import java.nio.ByteBuffer
import java.util.Base64

// Full paths have no per-word downsampling budget. A single contact can last
// up to 16 s. A 480 Hz panel would produce 7,681 events including the release.
internal const val MAX_RECORDING_POINTS = MAX_STROKE_POINTS
internal const val MAX_PACKET_POINTS = MAX_TRIALS * MAX_WORD_SWIPE_POINTS
internal const val ENCODED_POINT_SIZE = 24

/** Relative to the standard letter grid only. No screen size or time of day.
 * The decoder's input clock is Android uptimeMillis, an integer. Repeated
 * events (including identical coordinates at the same ms) are significant. */
internal class TrainingMotion(size: Int) {
    private val wire = ByteBuffer.allocate(18 * size.also { require(it in 3..MAX_RECORDING_POINTS) })

    fun add(x: Double, y: Double, ms: Int) {
        require(x.isFinite() && y.isFinite() && ms in 0..30000)
        wire.putDouble(x).putDouble(y).putShort(ms.toShort())
    }

    fun encode(): String {
        check(!wire.hasRemaining())
        // Every event has an integral number of Base64 quanta. Complete paths
        // concatenate without padding, separators or a second copy of points.
        return Base64.getUrlEncoder().withoutPadding().encodeToString(wire.array())
    }
}
