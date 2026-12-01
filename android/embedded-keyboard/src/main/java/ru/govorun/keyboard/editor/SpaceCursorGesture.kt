// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import kotlin.math.abs
import kotlin.math.sign

internal class SpaceCursorGesture(stableDensityDpi: Int) {
    // Cursor travel stays constant when the user resizes the layout or changes display scaling.
    val cellPixels = 18f * stableDensityDpi / 160f
    private var firstCell = 0
    private var lastOffset = 0

    fun reset() {
        firstCell = 0
        lastOffset = 0
    }

    fun move(dx: Float): Int {
        val cell = (dx / cellPixels).toInt()
        if (firstCell == 0) firstCell = cell
        // A continuing drag gains one position after leaving its first movement cell.
        val continuing = cell.sign == firstCell.sign && abs(cell) > abs(firstCell)
        val offset = cell + if (continuing) cell.sign else 0
        val change = offset - lastOffset
        lastOffset = offset
        return change
    }

    companion object {
        const val START_DELAY_MS = 200L
        fun isHorizontal(dx: Float, dy: Float) = abs(dy) <= .39f * abs(dx)
    }
}
