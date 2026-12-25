// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import kotlin.math.roundToInt

/** Coordinates refer to the free IME area, after system bars and cutouts. */
internal data class FloatingBox(val left: Int, val top: Int, val width: Int, val height: Int) {
    val right get() = left + width
    val bottom get() = top + height
}

internal enum class FloatingEdge { MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/** Size in dp, position as a fraction of the remaining travel on each axis. */
internal data class FloatingPlacement(
    val x: Float = .9f, val y: Float = .8f, val width: Float = 0f, val pitch: Float = 0f,
)

internal data class FloatingKeyGeometry(
    val area: FloatingBox, val density: Float, val header: Int, val rows: Int,
) {
    private fun px(dp: Float) = (dp * density).roundToInt()
    val handle = minOf(px(48f), (area.height - header).coerceAtLeast(0) / 4)
    private val controls = header + handle
    // Keep an eleven-letter row usable. A tablet can grow to full 48 dp keys.
    private val maxW = minOf(area.width, px(11 * 48f + 8f))
    private val minW = minOf(maxW, px(11 * 24f + 8f))
    private val maxH = minOf(area.height, controls + px(rows * 64f))
    private val minH = minOf(maxH, controls + px(rows * 32f))
    val snapDistance = px(24f)

    fun restore(position: FloatingPlacement): FloatingBox {
        val w = (if (position.width > 0) px(position.width) else minOf(px(352f),
            (area.width * .86f).roundToInt())).coerceIn(minW, maxW)
        val pitch = position.pitch.takeIf { it > 0 } ?: 46f
        val h = (controls + px(pitch * rows)).coerceIn(minH, maxH)
        return FloatingBox(
            area.left + (position.x.coerceIn(0f, 1f) * (area.width - w)).roundToInt(),
            area.top + (position.y.coerceIn(0f, 1f) * (area.height - h)).roundToInt(), w, h,
        )
    }

    fun save(b: FloatingBox, previous: FloatingPlacement) = FloatingPlacement(
        if (area.width == b.width) previous.x else (b.left - area.left).toFloat() / (area.width - b.width),
        if (area.height == b.height) previous.y else (b.top - area.top).toFloat() / (area.height - b.height),
        b.width / density, (b.height - controls).coerceAtLeast(1) / (rows * density),
    )

    // Work from the initial rectangle, so the opposite corner remains stationary
    // even after the pointer crosses the maximum or minimum size.
    fun drag(b: FloatingBox, edge: FloatingEdge, dx: Int, dy: Int): FloatingBox {
        if (edge == FloatingEdge.MOVE) return b.copy(
            left = (b.left + dx).coerceIn(area.left, area.right - b.width),
            top = (b.top + dy).coerceIn(area.top, area.bottom - b.height),
        )
        val left = edge == FloatingEdge.TOP_LEFT || edge == FloatingEdge.BOTTOM_LEFT
        val top = edge == FloatingEdge.TOP_LEFT || edge == FloatingEdge.TOP_RIGHT
        val w = if (left) (b.width - dx).coerceIn(minW, minOf(maxW, b.right - area.left))
            else (b.width + dx).coerceIn(minW, minOf(maxW, area.right - b.left))
        val h = if (top) (b.height - dy).coerceIn(minH, minOf(maxH, b.bottom - area.top))
            else (b.height + dy).coerceIn(minH, minOf(maxH, area.bottom - b.top))
        return FloatingBox(if (left) b.right - w else b.left, if (top) b.bottom - h else b.top, w, h)
    }

    fun docking(b: FloatingBox, edge: FloatingEdge, dy: Int) =
        edge == FloatingEdge.MOVE && dy >= snapDistance && b.bottom + dy >= area.bottom + snapDistance / 2
}
