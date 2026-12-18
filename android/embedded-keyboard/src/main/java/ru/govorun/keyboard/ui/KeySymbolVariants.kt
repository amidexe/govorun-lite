// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import ru.govorun.keyboard.*
internal fun KeyboardSurface.supportsSpaceLanguageSwipe(
    key: String?,
    prefs: SharedPreferences,
) =
    key == "Пробел" && !emoji && !numeric && page == KeyboardPage.LETTERS &&
        KeyboardPreferences.spaceLanguageSwipeEnabled(prefs)

internal fun KeyboardSurface.holdsEmoji(key: String?) =
    wordSwipeLayout && (key == "Эмодзи" || key == "," && !emojiKey)

internal fun KeyboardSurface.letterHoldDigits(prefs: SharedPreferences) =
    !numberRow && prefs.getBoolean(KeyboardPreferences.LONG_PRESS_DIGITS, true)

internal fun KeyboardSurface.symbolVariants(key: KeyArea): SymbolVariants? {
    val prefs = Appearance.prefs(context)
    if (emoji || numeric || KeyboardPreferences.symbolHoldMs(prefs) == 0) return null
    if (page != KeyboardPage.LETTERS) return KeyboardSymbolAlternates.find(page, russian, key.value)
    if (key.value.singleOrNull()?.isDigit() == true) {
        return KeyboardSymbolAlternates.find(KeyboardPage.SYMBOLS, russian, key.value)
    }
    return KeyboardLetterAlternates.find(key.value, russian, letterHoldDigits(prefs))
}

internal fun KeyboardSurface.showSymbolAlternates(key: KeyArea): Boolean {
    val variants = symbolVariants(key) ?: return false
    if (!symbolPopup.show(key, variants, upper && page == KeyboardPage.LETTERS)) return false
    held = true
    invalidate()
    overlayHost?.invalidate()
    return true
}
