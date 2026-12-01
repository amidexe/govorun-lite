package ru.govorun.keyboard

/** Menu order and release defaults observed on stock Gboard 18.5.6. */
data class SymbolVariants(val rows: List<List<String>>, val default: String)

object KeyboardSymbolAlternates {
    private fun v(default: String, vararg rows: List<String>) = SymbolVariants(rows.toList(), default)
    private val symbols = mapOf(
        "1" to v("¹", listOf("⅙", "⅐", "⅛", "⅑", "⅒"), listOf("¹", "½", "⅓", "¼", "⅕")),
        "2" to v("²", listOf("²", "⅔", "⅖")),
        "3" to v("³", listOf("⅗", "³", "¾", "⅜")),
        "4" to v("⁴", listOf("⁴", "⅘")),
        "5" to v("⁵", listOf("⅝", "⁵", "⅚")),
        "6" to v("⁶", listOf("⁶")),
        "7" to v("⁷", listOf("⁷", "⅞")),
        "8" to v("⁸", listOf("⁸")),
        "9" to v("⁹", listOf("⁹")),
        "0" to v("⁰", listOf("∅", "ⁿ", "⁰")),
        "#" to v("№", listOf("№")),
        "-" to v("_", listOf("—", "_", "–", "·")),
        "+" to v("±", listOf("±")),
        "(" to v("<", listOf("[", "<", "{")),
        ")" to v(">", listOf("]", "}", ">")),
        "*" to v("†", listOf("★", "†", "‡")),
        "!" to v("¡", listOf("¡")),
        "?" to v("¿", listOf("¿", "‽")),
        "." to v("…", listOf("…"))
    )
    private val more = mapOf(
        "•" to v("♪", listOf("♣", "♠", "♪", "♥", "♦")),
        "π" to v("Π", listOf("Ω", "Π", "μ")),
        "§" to v("¶", listOf("¶")),
        "^" to v("↑", listOf("←", "↑", "↓", "→")),
        "°" to v("′", listOf("′", "″")),
        "=" to v("≠", listOf("∞", "≠", "≈")),
        "{" to v("(", listOf("(")),
        "}" to v(")", listOf(")")),
        "%" to v("‰", listOf("‰", "℅")),
        "<" to v("≤", listOf("«", "≤", "‹", "⟨")),
        ">" to v("≥", listOf("⟩", "»", "≥", "›"))
    )

    fun find(page: KeyboardPage, russian: Boolean, key: String): SymbolVariants? = when (page) {
        KeyboardPage.SYMBOLS -> when (key) {
            "\"" -> if (russian) v("“", listOf("”", "„", "“", "«", "»")) else v("”", listOf("„", "“", "”", "«", "»"))
            "\$" -> if (russian) null else v("¢", listOf("₹", "¥", "₱"), listOf("€", "¢", "£"))
            "'" -> if (russian) v("‘", listOf("’", "‚", "‘", "‹", "›")) else v("’", listOf("‚", "‘", "’", "‹", "›"))
            "₽" -> if (russian) v("\$", listOf("₹", "¥", "₱"), listOf("€", "\$", "¢", "£")) else null
            else -> symbols[key]
        }
        KeyboardPage.MORE_SYMBOLS -> if (russian && key == "\$") v("¢", listOf("₹", "¥", "₱"), listOf("€", "¢", "£")) else more[key]
        else -> null
    }
}
