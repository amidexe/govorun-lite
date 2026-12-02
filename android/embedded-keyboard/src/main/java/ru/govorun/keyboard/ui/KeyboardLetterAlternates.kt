// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.SymbolVariants

/** Alternatives on the primary Russian and English layouts, in visual row order. */
internal object KeyboardLetterAlternates {
    private const val RUSSIAN_DIGIT_KEYS = "йцукенгшщз"
    private const val ENGLISH_DIGIT_KEYS = "qwertyuiop"
    private val punctuation = SymbolVariants(
        listOf(listOf("&", "%", "+", "\"", "-", ":", "'", "@"), listOf(";", "/", "(", ")", "#", "!", ",", "?")), ","
    )

    private fun menu(default: String, vararg rows: String) =
        SymbolVariants(rows.map { it.split(' ') }, default)

    private val russian = mapOf(
        "у" to menu("3", "3 у́"), "е" to menu("5", "е́ 5 ё"), "х" to menu("[", "[ ]"),
        "ф" to menu("@", "@"), "ы" to menu("#", "# ы́"), "в" to menu("₽", "₽ $"),
        "а" to menu("%", "% а́"), "п" to menu("&", "&"), "р" to menu("-", "- ₽"),
        "о" to menu("+", "+ о́"), "л" to menu("(", "("), "д" to menu(")", ")"),
        "ж" to menu("/", "\\ /"), "э" to menu("~", "э́ ~"), "я" to menu("*", "* я́"),
        "ч" to menu("\"", "« \" »"), "с" to menu("'", "'"), "м" to menu(":", ":"),
        "и" to menu(";", "; и́"), "т" to menu("!", "!"), "ь" to menu("ъ", "ъ ?"),
        "б" to menu("?", "? \\"), "ю" to menu("_", "ю́ _")
    )
    private val english = mapOf(
        "e" to menu("3", "ē ê ë", "è 3 é"), "r" to menu("4", "4 ř"), "y" to menu("6", "6 ÿ"),
        "u" to menu("7", "ū ü ù", "û 7 ú"), "i" to menu("8", "ì ï ī", "î 8 í"),
        "o" to menu("9", "õ ō ø œ", "ò ö ô ó 9"), "a" to menu("@", "æ ã å ā", "@ à á â ä"),
        "s" to menu("#", "ś # ß š ş"), "d" to menu("$", "$"), "f" to menu("%", "%"),
        "g" to menu("&", "& ğ"), "h" to menu("-", "- _"), "j" to menu("+", "+"),
        "k" to menu("(", "("), "l" to menu(")", "ł )"), "z" to menu("*", "ź * ż ž"),
        "x" to menu("\"", "« \" »"), "c" to menu("'", "ć ' ç č"), "v" to menu(":", ":"),
        "b" to menu(";", ";"), "n" to menu("!", "ń ! ñ"), "m" to menu("?", "? ḿ")
    )
    private val alternativesWithoutDigits = mapOf(
        "е" to menu("ё", "ё е́"), "у" to menu("у́", "у́"),
        "e" to menu("é", "ê é è ë ē"), "r" to menu("ř", "ř"), "y" to menu("ÿ", "ÿ"),
        "u" to menu("ú", "ū ü ú û ù"), "i" to menu("í", "ì ī ï í î"),
        "o" to menu("ó", "õ ō ø œ", "ò ö ô ó")
    )

    private fun layout(isRussian: Boolean, digits: Boolean): Map<String, SymbolVariants> = buildMap {
        putAll(if (isRussian) russian else english)
        val top = if (isRussian) RUSSIAN_DIGIT_KEYS else ENGLISH_DIGIT_KEYS
        top.forEachIndexed { index, letter ->
            val key = letter.toString()
            if (digits) {
                val digit = "1234567890"[index].toString()
                putIfAbsent(key, menu(digit, digit))
            } else {
                remove(key)
                alternativesWithoutDigits[key]?.let { put(key, it) }
            }
        }
    }

    private val russianLayouts = layout(true, true) to layout(true, false)
    private val englishLayouts = layout(false, true) to layout(false, false)

    fun find(key: String, russian: Boolean, digits: Boolean): SymbolVariants? {
        if (key == ".") return punctuation
        val layouts = if (russian) russianLayouts else englishLayouts
        return (if (digits) layouts.first else layouts.second)[key]
    }

    fun hint(key: String, russian: Boolean, digits: Boolean, showDigits: Boolean, showSymbols: Boolean): String? {
        val letter = key.singleOrNull()?.takeIf(Char::isLetter) ?: return null
        val digitKeys = if (russian) RUSSIAN_DIGIT_KEYS else ENGLISH_DIGIT_KEYS
        if (letter in digitKeys) return find(key, russian, digits)?.default?.takeIf { showDigits && digits }
        // Х keeps its brackets in the hold menu without printing a corner label.
        if (!showSymbols || russian && letter == 'х') return null
        return find(key, russian, digits)?.default
    }
}
