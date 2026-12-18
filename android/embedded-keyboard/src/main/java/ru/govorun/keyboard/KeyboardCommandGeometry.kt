// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import kotlin.math.roundToInt

internal const val COMMAND_ACTION_DP = 44
internal const val COMMAND_EDGE_DP = 1
internal const val DEFAULT_COMMAND_COLUMNS = 5

internal fun commandContentWidth(headerWidth: Int, density: Float): Int {
    val edge = (COMMAND_EDGE_DP * density).roundToInt() + (COMMAND_ACTION_DP * density).roundToInt()
    return (headerWidth - 2 * edge).coerceAtLeast(0)
}

/** The same pixel boundaries are used for drawing, hit testing and the settings preview. */
internal data class CommandSlots(val viewport: Int, val columns: Int) {
    // Repeat a whole viewport of columns. Fractional pixels never accumulate along a long row.
    fun boundary(index: Int): Int = (index.toLong() * viewport + columns / 2).div(columns).toInt()
    fun width(index: Int) = boundary(index + 1) - boundary(index)

    // The settings card has outer margins. Reduce spacing, never the number of visible tools.
    fun inPreview(space: Int) = copy(viewport = minOf(viewport, space.coerceAtLeast(0)))
}

/** Available width excludes the menu and the bird. Neither temporary action changes the grid. */
internal fun commandSlots(available: Int, density: Float, targetDp: Float, items: Int, columnLimit: Int = 0): CommandSlots {
    val space = available.coerceAtLeast(0)
    val minimum = (COMMAND_ACTION_DP * density).roundToInt().coerceAtLeast(1)
    val target = (targetDp * density).roundToInt().coerceAtLeast(minimum)
    // A user limit narrows the scrolling viewport only. Every tool keeps its own slot.
    val capacity = if (columnLimit > 0) minOf(items, columnLimit) else items
    val columns = minOf(capacity, space / minimum).coerceAtLeast(1)
    val viewport = if (items == 0) 0 else minOf(space, columns * target)
    return CommandSlots(viewport, columns)
}
