// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Reclaim unused edges without pulling the main word away from the keyboard centre. */
internal fun candidateSlots(width: Int, left: Int, right: Int, minButton: Int): IntArray {
    val minimum = minOf(minButton, width / 3)
    // Two equal 32% side cells leave the main word a slightly wider 36%.
    // Round the sides together so an odd pixel can't move the centre line.
    val full = width + left + right
    val preferred = full - 2 * (full * .32f).roundToInt()
    val symmetricLimit = width - abs(left - right) - 2 * minimum
    val centre = minOf(preferred, maxOf(minimum, symmetricLimit))
    val first = ((width - centre + right - left) / 2).coerceIn(minimum, width - minimum - centre)
    return intArrayOf(first, centre, width - first - centre)
}

/** Borrow spare centre space first. Any remaining overflow can scroll on either edge. */
internal fun fitCandidateWidths(slots: IntArray, left: Int, centre: Int, right: Int,
    leftInset: Int = 0, rightInset: Int = 0) {
    val width = slots.sum()
    // With only the typed text, there is no centre suggestion to scroll towards.
    if (centre == 0 && right == 0) {
        slots[0] = maxOf(slots[0], left)
        slots[1] = 0
        slots[2] = (width - slots[0]).coerceAtLeast(0)
        return
    }
    val sideNeed = maxOf(left - slots[0], right - slots[2])
    slots[1] = maxOf(centre, slots[1] - 2 * sideNeed.coerceAtLeast(0))
    val start = centreStart(slots[1], width, leftInset, rightInset)
    slots[0] = maxOf(left, start)
    slots[2] = maxOf(right, width - start - slots[1])
}

private fun centreStart(middle: Int, width: Int, left: Int, right: Int): Int {
    // A word longer than the entire viewport must be readable from its beginning.
    if (middle >= width) return 0
    return ((width + right - left - middle) / 2).coerceIn(0, width - middle)
}

internal fun candidateHome(first: Int, middle: Int, width: Int, left: Int, right: Int): Int =
    if (middle == 0) 0 else (first - centreStart(middle, width, left, right)).coerceAtLeast(0)

/** Preserve the common baseline and height, even for large system font sizes. */
internal fun candidateScale(naturalWidth: Float, available: Int): Float =
    if (naturalWidth <= available || naturalWidth <= 0f) 1f
    else (available / naturalWidth).coerceAtLeast(.8f)

internal fun fitCandidateLabels(slots: IntArray, buttons: List<CandidateButton>, leftInset: Int,
    rightInset: Int, measure: TextPaint) {
    fun needed(index: Int): Int {
        val button = buttons[index]
        val text = button.text
        if (text.isEmpty()) return 0
        // Pooled buttons may still have the scale of a previous, longer label.
        measure.set(button.paint)
        measure.textScaleX = 1f
        val natural = measure.measureText(text, 0, text.length)
        val padding = button.paddingLeft + button.paddingRight
        val scale = candidateScale(natural, slots[index] - padding)
        if (button.textScaleX != scale) button.textScaleX = scale
        val width = if (scale == 1f) natural else button.paint.measureText(text, 0, text.length)
        return maxOf(button.minWidth, ceil(width).toInt() + padding)
    }
    // Keep symmetric padding so the visual and touch centres agree after borrowing space.
    fitCandidateWidths(slots, needed(0), needed(1), needed(2), leftInset, rightInset)
}
