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

internal fun wideCommandRow(available: Int, density: Float) =
    available >= commandContentWidth((ru.govorun.keyboard.ui.WIDE_KEYBOARD_DP * density).roundToInt(), density)

/** Available width excludes the menu and the bird. Neither temporary action changes the grid. */
internal fun commandSlots(
    available: Int, density: Float, targetDp: Float, items: Int, columnLimit: Int = 0,
    wide: Boolean = false, position: KeyboardCommandPosition = KeyboardCommandPosition.CENTER,
): CommandSlots {
    val space = available.coerceAtLeast(0)
    val minimum = (COMMAND_ACTION_DP * density).roundToInt().coerceAtLeast(1)
    val target = (targetDp * density).roundToInt().coerceAtLeast(minimum)
    val capacity = if (!wide && columnLimit > 0) minOf(items, columnLimit) else items
    val columns = minOf(capacity, space / minimum).coerceAtLeast(1)
    // The two fixed actions flank the viewport. The distance between their centres
    // spans n + 1 equal intervals. An explicitly aligned group stays at its edge.
    val viewport = when {
        items == 0 -> 0
        wide && items > columns -> space
        wide && position == KeyboardCommandPosition.CENTER && columns > 1 ->
            ((space + minimum).toLong() * columns + (columns + 1) / 2)
                .div(columns + 1).toInt().coerceAtMost(space)
        else -> minOf(space, columns * target)
    }
    return CommandSlots(viewport, columns)
}
