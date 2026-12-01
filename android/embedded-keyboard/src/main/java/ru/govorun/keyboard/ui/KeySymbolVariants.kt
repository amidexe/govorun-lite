// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.*

internal fun KeyboardSurface.holdsLanguage(key: String?) =
    key == "Пробел" && !emoji && !numeric && page == KeyboardPage.LETTERS

internal fun KeyboardSurface.holdsEmoji(key: String?) =
    wordSwipeLayout && (key == "Эмодзи" || key == "," && !emojiKey)

internal fun KeyboardSurface.symbolVariants(key: KeyArea): SymbolVariants? {
    if (emoji || numeric || KeyboardPreferences.symbolHoldMs(Appearance.prefs(context)) == 0) return null
    if (page != KeyboardPage.LETTERS) return KeyboardSymbolAlternates.find(page, russian, key.value)
    if (key.value.singleOrNull()?.isDigit() == true) {
        return KeyboardSymbolAlternates.find(KeyboardPage.SYMBOLS, russian, key.value)
    }
    val digits = !numberRow && Appearance.prefs(context).getBoolean(KeyboardPreferences.LONG_PRESS_DIGITS, true)
    return KeyboardLetterAlternates.find(key.value, russian, digits)
}

internal fun KeyboardSurface.showSymbolAlternates(key: KeyArea): Boolean {
    val variants = symbolVariants(key) ?: return false
    val letters = page == KeyboardPage.LETTERS
    if (!symbolPopup.show(key, variants, letters, upper && letters)) return false
    held = true
    invalidate()
    overlayHost?.invalidate()
    return true
}
