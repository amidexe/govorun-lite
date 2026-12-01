package ru.govorun.keyboard.ui

import android.content.SharedPreferences

internal object KeyboardDigitHints {
    const val PREF = "hints"
    val typeface by lazy { android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD) }
    fun enabled(prefs: SharedPreferences) = prefs.getBoolean(PREF, true) &&
        prefs.getBoolean(KeyboardPreferences.LONG_PRESS_DIGITS, true)

    fun digit(key: String, russian: Boolean): String? {
        if (key.length != 1) return null
        val top = if (russian) "йцукенгшщз" else "qwertyuiop"
        val index = top.indexOf(key.single())
        return "1234567890".getOrNull(index)?.toString()
    }
}
