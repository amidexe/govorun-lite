// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import ru.govorun.keyboard.KeyboardHeight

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

    fun doubleSpacePeriod(prefs: SharedPreferences) = prefs.getBoolean(PERIOD, true)

    fun symbolHoldMs(prefs: SharedPreferences) =
        prefs.getInt(SYMBOL_HOLD_MS, DEFAULT_SYMBOL_HOLD_MS).coerceIn(0, MAX_SYMBOL_HOLD_MS)

    const val LONG_PRESS_DIGITS = "long_press_digits"
    const val DIGIT_HINTS = "hints"
    const val SYMBOL_HINTS = "letter_symbol_hints"
    fun digitHints(prefs: SharedPreferences) = prefs.getBoolean(DIGIT_HINTS, false)
    fun symbolHints(prefs: SharedPreferences) = prefs.getBoolean(SYMBOL_HINTS, false)
    const val SOUND = "key_sound"
    const val SUGGESTIONS = "show_word_suggestions"
    const val TYPED_SUGGESTIONS = "typed_suggestions"
    const val SYSTEM_USER_DICTIONARY = "system_user_dictionary"
    const val PROFANITY = "filter_profanity"

    fun systemUserDictionaryEnabled(prefs: SharedPreferences) = prefs.getBoolean(SYSTEM_USER_DICTIONARY, false)

    fun height(prefs: SharedPreferences) = KeyboardHeight.nearestSelection(prefs.getInt(HEIGHT, KeyboardHeight.DEFAULT))

    val fontPercentages = 70..200
    val fontChoices = listOf(85, 100, 115, 130, 150, 180, 200)
}
