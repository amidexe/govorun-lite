// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.Resources
import android.graphics.RectF
import ru.govorun.keyboard.*

internal fun splitPreference(resources: Resources) = if (KeyboardGeometry.landscape(resources))
    KeyboardPreferences.SPLIT_LANDSCAPE else KeyboardPreferences.SPLIT_PORTRAIT

internal const val WIDE_KEYBOARD_DP = 2 * 6 * 36 + 48

/** Six Russian letters per thumb. Reserve at least a key between the two groups.
 * On a tablet cap the reach instead of stretching the keys across half the display. */
internal fun splitWingWidth(width: Float, density: Float): Float {
    val minimum = 6 * 36f * density
    if (width < WIDE_KEYBOARD_DP * density) return 0f
    return (width / 3).coerceIn(minimum, 6 * 44f * density)
}

internal fun KeyboardSurface.splitState(): Boolean? {
    if (!supportsSplit || compact || emoji && !emojiSearching) return null
    val density = resources.displayMetrics.density
    val available = if (width > 0) width.toFloat() else resources.configuration.screenWidthDp * density
    if (splitWingWidth(available, density) == 0f) return null
    return Appearance.prefs(context).getBoolean(splitPreference(resources), false)
}

// When repeats are off, keep the middle letter on the right. The right
// thumb keeps its familiar targets. Never duplicate a digit or punctuation.
internal fun splitIndex(size: Int, right: Boolean, letters: Boolean, duplicate: Boolean = true): Int =
    if (letters && (right || !duplicate)) size / 2 else (size + 1) / 2

// All math keys fit without scrolling. Keep the same operators when joining
// the two halves, and place zero directly under the 2 / 5 / 8 column.
internal object WideNumberPad {
    val extraOperators = listOf("<", ">", "≤", "≥", "≈", "≠", "‰", "±")
    val rows = listOf(
        listOf("-", "+", "*", "/", "1", "2", "3", "%"),
        listOf("(", ")", "{", "}", "4", "5", "6", "="),
        listOf("√", "^", "×", "÷", "7", "8", "9", "⌫"),
    )
    val weights = listOf(1f, 1f, 1f, 1f, 2f, 2f, 2f, 1f)
    val splitWeights = List(8) { 1f }
    val bottom = BottomRow(listOf("АБВ", "!?#", ",", "Пробел", "0", ".", "↵"),
        listOf(1.5f, 1.5f, 1f, 2f, 2f, 1.5f, 1.5f))
    val splitBottom = BottomRow(bottom.keys, List(bottom.keys.size) { 1f })
}

// A number, PIN, phone or date field must never gain general calculator
// operators. Reuse its permitted keys and keep the digits in a single grid.
internal object SplitField {
    val digits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9")
    val number = digits + listOf(",", "0", ".")
    val phone = digits + listOf("+", "0", ".")
    val numberControls = listOf("-", "Пробел", "⌫", "↵")
    val phoneControls = listOf("АБВ", "⌫", "↵")
}

internal fun KeyboardSurface.layoutSplitField(field: NumericKeyboard, top: Float, height: Float) {
    val number = field == NumericKeyboard.NUMBER
    val edge = KeyboardGeometry.rowEdge(d, resources, false)
    val controls = if (number) SplitField.numberControls else SplitField.phoneControls
    val digits = if (number) SplitField.number else SplitField.phone
    val pitch = (splitWing - edge) / 3
    val start = width - splitWing
    for ((i, key) in controls.withIndex()) {
        keys.add(KeyArea(key, RectF(edge, top + height * i / controls.size,
            edge + pitch * 1.5f, top + height * (i + 1) / controls.size)))
    }
    for ((i, key) in digits.withIndex()) {
        val col = i % 3
        val row = i / 3
        keys.add(KeyArea(key, RectF(start + pitch * col, top + height * row / 4,
            start + pitch * (col + 1), top + height * (row + 1) / 4)))
    }
}

// Swipe decoding accepts one rectangle per letter. Choose the copy near this trace.
internal fun distanceToKey(points: List<TracePoint>, bounds: FloatArray): Double {
    val cx = (bounds[0] + bounds[2]) / 2
    val cy = (bounds[1] + bounds[3]) / 2
    return points.minOfOrNull {
        val dx = (it.x - cx) / (bounds[2] - bounds[0])
        val dy = (it.y - cy) / (bounds[3] - bounds[1])
        dx * dx + dy * dy
    } ?: Double.POSITIVE_INFINITY
}
