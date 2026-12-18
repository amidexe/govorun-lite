package ru.govorun.keyboard

data class SymbolVariants(val rows: List<List<String>>, val default: String)

/** Hold menus on the symbol pages. Rows are in visual order, from top to bottom and left to right. */
object KeyboardSymbolAlternates {
    private fun menu(default: Char, vararg rows: String) =
        SymbolVariants(rows.map { row -> row.map(Char::toString) }, default.toString())

    internal val punctuation = menu(',', "&%+\"-:'@", ";/()#!,?")
    private val shared = mapOf(
        '1' to menu('¹', "⅙⅐⅛⅑⅒", "¹½⅓¼⅕"), '2' to menu('²', "²⅔⅖"), '3' to menu('³', "⅗³¾⅜"),
        '4' to menu('⁴', "⁴⅘"), '5' to menu('⁵', "⅝⁵⅚"), '6' to menu('⁶', "⁶"),
        '7' to menu('⁷', "⁷⅞"), '8' to menu('⁸', "⁸"), '9' to menu('⁹', "⁹"), '0' to menu('⁰', "∅ⁿ⁰"),
        '-' to menu('–', "—–_"), '+' to menu('±', "±"), '.' to punctuation,
    )
    private val symbols = mapOf(
        '&' to menu('§', "§¶"), '#' to menu('№', "№"), '%' to menu('‰', "‰"),
        '_' to menu('-', "—-–"), '(' to menu('<', "⟨[<{"), ')' to menu('>', "⟩]}>"),
        '/' to menu('\\', "\\"), '@' to menu('~', "~`"), '*' to menu('…', "…"),
        ':' to menu('{', "{"), ';' to menu('}', "}"), '!' to menu('¡', "¡"), '?' to menu('¿', "¿"),
    )
    private val russianSymbols = mapOf(
        '₽' to menu('$', "₿¢¥", "£\$€"),
        '"' to menu('“', "”„“«»"),
        '\'' to menu('‘', "’‚‘‹›"),
    )
    private val englishSymbols = mapOf(
        '$' to menu('₽', "₿¢¥", "£₽€"),
        '"' to menu('”', "„“”«»"),
        '\'' to menu('’', "‚‘’‹›"),
    )
    private val more = mapOf(
        '<' to menu('≤', "≤"), '>' to menu('≥', "≥"), '=' to menu('≠', "≈≠"),
        'α' to menu('π', "πβγ"), '°' to menu('⌀', "⌀"), '•' to menu('©', "™©®"),
    )

    fun find(page: KeyboardPage, russian: Boolean, key: String): SymbolVariants? {
        val symbol = key.singleOrNull() ?: return null
        return when (page) {
            KeyboardPage.SYMBOLS -> shared[symbol] ?: symbols[symbol] ?:
                (if (russian) russianSymbols else englishSymbols)[symbol]
            KeyboardPage.MORE_SYMBOLS -> shared[symbol] ?: more[symbol]
            else -> null
        }
    }
}
