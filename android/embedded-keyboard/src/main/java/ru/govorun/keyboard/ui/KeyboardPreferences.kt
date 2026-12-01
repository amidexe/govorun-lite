// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.Resources
import android.util.TypedValue

internal object KeyboardPreferences {
    const val HEIGHT = "height"
    const val FONT = "keyboard_font_size"
    const val WORD_SWIPE = "word_swipe"
    const val CURSOR = "space_cursor"
    const val GESTURE_DELETE = "gesture_delete"
    const val CAPITALS = "auto_capitals"
    const val PERIOD = "double_space_period"
    const val SYMBOL_HOLD_MS = "symbol_hold_ms"
    const val DEFAULT_SYMBOL_HOLD_MS = 300
    const val MAX_SYMBOL_HOLD_MS = 500

    fun doubleSpacePeriod(prefs: android.content.SharedPreferences) = prefs.getBoolean(PERIOD, true)

    fun symbolHoldMs(prefs: android.content.SharedPreferences) =
        prefs.getInt(SYMBOL_HOLD_MS, DEFAULT_SYMBOL_HOLD_MS).coerceIn(0, MAX_SYMBOL_HOLD_MS)

    const val LONG_PRESS_DIGITS = "long_press_digits"
    const val SOUND = "key_sound"
    const val SUGGESTIONS = "show_word_suggestions"
    const val TYPED_SUGGESTIONS = "typed_suggestions"
    const val PROFANITY = "filter_profanity"

    val heights = listOf(80, 90, 100, 110, 120)
    val fonts = listOf(0, 85, 100, 115, 130)

    fun fontPixels(size: Float, unit: Float, resources: Resources, percent: Int): Float {
        if (percent != 0) return size * unit * percent.coerceIn(70, 150) / 100f
        val display = resources.displayMetrics
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, display) * unit / display.density
    }
}
