// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import java.text.BreakIterator
import java.util.Locale
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyboardSymbolAlternates
import ru.govorun.keyboard.SymbolVariants

// User glyphs (including ↵, ⇧, ⌫ and letters) must never be treated as editor actions.
internal const val LITERAL_KEY = "\u0001"

// Digits share the built-in keys' sizing and input path. Other custom glyphs stay literal.
internal fun String.digitLabel(): String? = when {
    length == 1 && this[0] in '0'..'9' -> this
    length == 2 && this[0] == LITERAL_KEY[0] && this[1] in '0'..'9' -> substring(1)
    else -> null
}

internal fun List<String>.includesDigits() = size >= 10 && ('0'..'9').all { digit -> any { it.singleOrNull() == digit } }

internal const val SYMBOL_ROW_ENABLED = "symbol_row_pinned"

internal enum class ExtraRow(val title: String) {
    OFF("Выключен"), DIGITS("Цифры"), SYMBOLS("Символы");

    companion object {
        // Older test builds allowed both switches. Keep the configured row accessible.
        fun from(digits: Boolean, symbols: Boolean) = when {
            symbols -> SYMBOLS
            digits -> DIGITS
            else -> OFF
        }
    }
}

internal fun SharedPreferences.extraRow() =
    ExtraRow.from(getBoolean("numbers", false), getBoolean(SYMBOL_ROW_ENABLED, false))

internal fun SharedPreferences.Editor.setExtraRow(row: ExtraRow) {
    putBoolean("numbers", row == ExtraRow.DIGITS)
    putBoolean(SYMBOL_ROW_ENABLED, row == ExtraRow.SYMBOLS)
}

internal const val LANDSCAPE_SYMBOLS = "landscape_symbol_row"
internal const val CUSTOM_SYMBOLS = "symbol_row_custom"
internal const val MAX_ROW_SYMBOLS = 13
internal const val MAX_HOLD_SYMBOLS = 40
internal const val MAX_SYMBOL_TEXT = 128
internal const val MAX_HOLD_TEXT = 512
internal const val DEFAULT_SYMBOLS = "#@()\"/:-?!"

internal fun rowGlyphs(text: String): List<String>? = glyphs(text, MAX_ROW_SYMBOLS, MAX_SYMBOL_TEXT)

private fun glyphs(text: String, limit: Int, length: Int): List<String>? {
    if (text.isEmpty() || text.length > length || text.any {
            it.isWhitespace() || it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'
        }) return null
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
    val parts = ArrayList<String>(minOf(limit, text.length))
    var start = iterator.first()
    while (true) {
        val end = iterator.next()
        if (end == BreakIterator.DONE) return parts
        if (parts.size == limit) return null
        when (Character.getType(text.codePointAt(start))) {
            Character.FORMAT.toInt(), Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(),
            Character.SURROGATE.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> return null
        }
        parts.add(text.substring(start, end))
        start = end
    }
}

internal fun holdGlyphs(text: String): List<String>? = glyphs(text, MAX_HOLD_SYMBOLS, MAX_HOLD_TEXT)?.takeIf {
    it.distinct().size == it.size
}

// Short holds keep the familiar horizontal strip. The first choice stays nearest the key.
internal fun holdMenu(extra: List<String>, lines: Int = (extra.size + 7) / 8): SymbolVariants {
    val columns = (extra.size + lines - 1) / lines
    return SymbolVariants(extra.chunked(columns).asReversed(), extra.first())
}

// Keep the familiar grid when it fits. On short screens trade rows for columns
// only when that makes the targets larger, preserving the release choice.
internal fun SymbolVariants.fitAboveKey(width: Int, height: Int, cell: Int): SymbolVariants {
    val count = rows.sumOf { it.size }
    if (count <= 8 || height >= rows.size * cell) return this
    val lines = (rows.size downTo 1).maxBy { n ->
        minOf(cell, width / ((count + n - 1) / n), height / n)
    }
    if (lines == rows.size) return this
    return holdMenu(rows.asReversed().flatten(), lines).copy(default = default)
}

// One preference keeps the row and its overrides together on export and import.
// The first line is the original plain row. Subsequent lines contain "key alternatives".
internal data class RowConfig(val text: String = DEFAULT_SYMBOLS, val holds: Map<String, String> = emptyMap()) {
    fun encode(): String = buildString {
        append(text)
        for ((key, extra) in holds) append('\n').append(key).append(' ').append(extra)
    }

    companion object {
        fun decode(value: String): RowConfig? {
            if (value.length > MAX_SYMBOL_TEXT + MAX_ROW_SYMBOLS * (MAX_SYMBOL_TEXT + MAX_HOLD_TEXT + 2)) return null
            val lines = value.split('\n', limit = MAX_ROW_SYMBOLS + 2)
            val keys = rowGlyphs(lines.first()) ?: return null
            val holds = mutableMapOf<String, String>()
            for (line in lines.drop(1)) {
                val key = line.substringBefore(' ')
                val extra = line.substringAfter(' ', "")
                if (key !in keys || key in holds || holdGlyphs(extra) == null) return null
                holds[key] = extra
            }
            return RowConfig(lines.first(), holds)
        }
    }
}

internal class SymbolRow(config: RowConfig, private val landscape: Boolean = true) {
    fun visibleIn(isLandscape: Boolean) = !isLandscape || landscape

    val includesDigits: Boolean
    val keys: List<String>
    init {
        val glyphs = requireNotNull(rowGlyphs(config.text))
        includesDigits = glyphs.includesDigits()
        keys = glyphs.map { LITERAL_KEY + it }
    }
    private val custom = config.holds.mapValues { (_, text) ->
        val extra = holdGlyphs(text)!!
        holdMenu(extra)
    }

    fun variants(glyph: String, russian: Boolean) = custom[glyph] ?: symbolVariantsForRow(glyph, russian)
}

internal fun SharedPreferences.symbolConfig() =
    getString(CUSTOM_SYMBOLS, null)?.let(RowConfig::decode) ?: RowConfig()

internal fun KeyboardSurface.loadSymbolRow(prefs: SharedPreferences) {
    symbolRow = if (prefs.extraRow() == ExtraRow.SYMBOLS)
        SymbolRow(prefs.symbolConfig(), prefs.getBoolean(LANDSCAPE_SYMBOLS, true)) else null
}

internal fun symbolVariantsForRow(glyph: String, russian: Boolean): SymbolVariants? {
    val extra = when (glyph) {
        "/" -> "\\~"; "-" -> "—–⁻"; "_" -> "\u0060~"; "=" -> "+≠≈"; "|" -> "&\\"
        "<" -> "[{(≤"; ">" -> "]})≥"; "@" -> "\$~\u0060&*"; "#" -> "№%"
        "(" -> "[{<"; ")" -> "]}>"; ":" -> ";\"'"; "—" -> "–-"
        "₽", "$" -> return KeyboardSymbolAlternates.find(KeyboardPage.SYMBOLS, glyph == "₽", glyph)
        "±" -> "+−⁺⁻"; "×" -> "÷·"; "√" -> "^π"; "≈" -> "≠="; "≤" -> "<"; "≥" -> ">"
        "°" -> "ΩμΔ"; "→" -> "←⇌"
        else -> return KeyboardSymbolAlternates.find(KeyboardPage.SYMBOLS, russian, glyph)
            ?: KeyboardSymbolAlternates.find(KeyboardPage.MORE_SYMBOLS, russian, glyph)
    }
    return SymbolVariants(listOf(extra.map { it.toString() }), extra.first().toString())
}
