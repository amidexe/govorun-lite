// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import ru.govorun.keyboard.KeyboardHeight
import ru.govorun.keyboard.KeyboardTypography

internal object KeyboardPreferences {
    const val HEIGHT = "height"
    const val PORTRAIT_HEIGHT = "height_portrait"
    const val LANDSCAPE_HEIGHT = "height_landscape"
    const val AUTO_BOTTOM = "keyboard_automatic_bottom"
    const val MANUAL_BOTTOM = "keyboard_manual_bottom_dp"
    val manualBottomSteps = (0..24 step 4).toList()
    private const val OLD_POSITION = "bottom_position"
    private const val LEGACY_BOTTOM_OFFSET = "bottom_offset_dp"
    val bottomPositionKeys = setOf(AUTO_BOTTOM, MANUAL_BOTTOM, OLD_POSITION, LEGACY_BOTTOM_OFFSET)
    const val FONT = "keyboard_font_size"
    const val KEY_DEPTH = "keyboard_key_depth"
    const val LAST_MANUAL_FONT = "keyboard_last_manual_font_size"
    const val WORD_SWIPE = "word_swipe"
    private const val LEGACY_SPACE_GESTURES = "space_cursor"
    const val CURSOR = "space_trackpad"
    const val LANGUAGE_SWIPE = "space_language_swipe"
    const val SWAP_COMMA_AND_UTILITY = "swap_comma_and_utility"
    const val SYMBOLS_PREFER_NUMBERS = "keyboard_symbols_prefer_numbers"
    const val GESTURE_DELETE = "gesture_delete"
    const val CAPITALS = "auto_capitals"
    const val PERIOD = "double_space_period"
    const val PUNCTUATION_SPACES = "punctuation_spaces"
    const val KEY_PRESS_PREVIEW = "key_press_preview"
    const val SYMBOL_HOLD_MS = "symbol_hold_ms"
    const val DEFAULT_SYMBOL_HOLD_MS = 300
    const val MAX_SYMBOL_HOLD_MS = 500

    fun doubleSpacePeriod(prefs: SharedPreferences) = prefs.getBoolean(PERIOD, true)
    fun punctuationSpaces(prefs: SharedPreferences) = prefs.getBoolean(PUNCTUATION_SPACES, true)

    fun spaceCursorEnabled(prefs: SharedPreferences) =
        prefs.getBoolean(CURSOR, prefs.getBoolean(LEGACY_SPACE_GESTURES, true))

    fun spaceLanguageSwipeEnabled(prefs: SharedPreferences) =
        prefs.getBoolean(LANGUAGE_SWIPE, prefs.getBoolean(LEGACY_SPACE_GESTURES, true))

    fun compactInLandscape(prefs: SharedPreferences) = prefs.getBoolean(COMPACT_IN_LANDSCAPE, false)

    fun keyPressPreviewEnabled(prefs: SharedPreferences) =
        prefs.getBoolean(KEY_PRESS_PREVIEW, symbolHoldMs(prefs) > 0)

    fun symbolHoldMs(prefs: SharedPreferences) =
        prefs.getInt(SYMBOL_HOLD_MS, DEFAULT_SYMBOL_HOLD_MS).coerceIn(0, MAX_SYMBOL_HOLD_MS)

    const val LONG_PRESS_DIGITS = "long_press_digits"
    const val SYMBOL_HINTS = "letter_symbol_hints"
    fun symbolHints(prefs: SharedPreferences) = prefs.getBoolean(SYMBOL_HINTS, false)
    const val SOUND = "key_sound"
    const val AUTO_COMMANDS = "keyboard_auto_commands"
    const val SUGGESTIONS = "show_word_suggestions"
    const val DYNAMIC_SUGGESTIONS = "dynamic_suggestion_row"
    const val SUGGEST_IMPROVEMENTS = "suggest_text_improvements"
    const val TYPED_SUGGESTIONS = "typed_suggestions"
    const val NEXT_WORD_SUGGESTIONS = "next_word_suggestions"
    const val SYSTEM_USER_DICTIONARY = "system_user_dictionary"
    const val SAVE_NEW_WORDS_TO_ANDROID = "save_new_words_to_android"
    const val PROFANITY = "filter_profanity"

    fun suggestsWhileTyping(prefs: SharedPreferences) =
        prefs.getBoolean(SUGGESTIONS, true) && prefs.getBoolean(TYPED_SUGGESTIONS, true)

    fun dynamicSuggestions(prefs: SharedPreferences) = prefs.getBoolean(DYNAMIC_SUGGESTIONS, false)
    fun suggestImprovements(prefs: SharedPreferences) = prefs.getBoolean(SUGGEST_IMPROVEMENTS, true)

    fun systemUserDictionaryEnabled(prefs: SharedPreferences) = prefs.getBoolean(SYSTEM_USER_DICTIONARY, false)

    fun saveNewWordsToAndroid(prefs: SharedPreferences) =
        !prefs.getBoolean("learn_words", true) || prefs.getBoolean(SAVE_NEW_WORDS_TO_ANDROID, true)

    fun heightKey(landscape: Boolean) = if (landscape) LANDSCAPE_HEIGHT else PORTRAIT_HEIGHT

    fun resetAppearance(editor: SharedPreferences.Editor) {
        listOf("mode", "color", "borders", KEY_DEPTH, KEY_RECORDING_EFFECT,
            HEIGHT, PORTRAIT_HEIGHT, LANDSCAPE_HEIGHT, FONT, LAST_MANUAL_FONT, KeyboardTypography.WEIGHT,
        ).forEach(editor::remove)
        bottomPositionKeys.forEach(editor::remove)
    }

    fun height(prefs: SharedPreferences, landscape: Boolean): Int {
        // Published versions saved one scale. Each orientation inherits it until edited.
        val inherited = prefs.getInt(HEIGHT, KeyboardHeight.DEFAULT)
        return KeyboardHeight.nearestSelection(prefs.getInt(heightKey(landscape), inherited))
    }

    fun automaticBottom(prefs: SharedPreferences) = prefs.getBoolean(
        AUTO_BOTTOM, !prefs.contains(OLD_POSITION) && !prefs.contains(LEGACY_BOTTOM_OFFSET) && !prefs.contains(MANUAL_BOTTOM),
    )

    fun manualBottom(prefs: SharedPreferences): Int {
        val saved = when {
            prefs.contains(MANUAL_BOTTOM) -> prefs.getInt(MANUAL_BOTTOM, 0)
            prefs.contains(OLD_POSITION) -> when (prefs.getString(OLD_POSITION, null)) {
                "LOW" -> 0
                "HIGH" -> 16
                else -> 8
            }
            // The compact base moved down by roughly 2 dp after the original offset slider.
            prefs.contains(LEGACY_BOTTOM_OFFSET) -> prefs.getInt(LEGACY_BOTTOM_OFFSET, 0).coerceIn(0, 16) + 2
            else -> 0
        }
        return manualBottomSteps.minBy { kotlin.math.abs(it - saved) }
    }

    fun extraBottomDp(prefs: SharedPreferences) = if (automaticBottom(prefs)) 0 else manualBottom(prefs)

    val fontPercentages = 70..200
    val fontChoices = listOf(85, 100, 115, 130, 150, 180, 200)
}

// Prediction extends typed suggestions. A legacy opt-out disables the whole row of words.
internal enum class WordSuggestionMode(val show: Boolean, val nextWord: Boolean) {
    CONTEXT(true, true),
    CURRENT(true, false),
    OFF(false, false);

    companion object {
        // Visibility must never overwrite the preference for the prediction model.
        fun setVisible(editor: SharedPreferences.Editor, visible: Boolean) {
            editor.putBoolean(KeyboardPreferences.SUGGESTIONS, visible)
            editor.remove(KeyboardPreferences.TYPED_SUGGESTIONS)
        }

        fun setNextWord(editor: SharedPreferences.Editor, enabled: Boolean) {
            editor.putBoolean(KeyboardPreferences.NEXT_WORD_SUGGESTIONS, enabled)
        }

        fun affectedBy(key: String?) = key == null || key == KeyboardPreferences.SUGGESTIONS ||
            key == KeyboardPreferences.TYPED_SUGGESTIONS || key == KeyboardPreferences.NEXT_WORD_SUGGESTIONS

        fun read(prefs: SharedPreferences) = when {
            !KeyboardPreferences.suggestsWhileTyping(prefs) -> OFF
            prefs.getBoolean(KeyboardPreferences.NEXT_WORD_SUGGESTIONS, true) -> CONTEXT
            else -> CURRENT
        }
    }
}
