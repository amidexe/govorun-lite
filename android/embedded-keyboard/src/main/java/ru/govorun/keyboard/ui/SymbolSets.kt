// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences

internal const val SAVED_SYMBOL_ROWS = "symbol_row_sets"
internal const val MAX_SET_NAME = 40
internal const val MAX_SETS = 32
private const val MAX_LIBRARY_BYTES = 48 * 1024

internal val symbolPresets by lazy {
    linkedMapOf(
        "Обычные" to RowConfig(),
        "Математика" to RowConfig("=±×÷√π²₂∫∞°", mapOf(
            "=" to "≠≈≡≤≥<>≪≫≃∝",
            "±" to "∓+−⁺⁻₊₋",
            "×" to "·⋅∗⊗⊕∧∨¬",
            "÷" to "½⅓⅔¼¾⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞⁄",
            "√" to "∛∜^∑∏∆",
            "π" to "αβγδεζηθικλμνξορστυφχψωΓΔΘΛΞΠΣΦΨΩ",
            "²" to "³¹⁰⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿ",
            "₂" to "₃₁₀₄₅₆₇₈₉₊₋₌₍₎",
            "∫" to "∂∇∬∭∮∯∰′″",
            "∞" to "∈∉⊂⊆⊃⊇∩∪∅∀∃ℕℤℚℝℂ→←↔⇒⇔",
            "°" to "′″∠⊥∥△℃℉",
        )),
        "Программирование" to RowConfig("{}[]()<>/\\|=_", mapOf(
            "{" to "«\"'“", "}" to "»\"'”",
            "[" to "@#&", "]" to ";:,",
            "(" to "?!", ")" to ";:",
            "<" to "≤«", ">" to "≥»",
            "/" to "*%÷", "\\" to "~\u0060", "|" to "&!^",
            "=" to "+-!~", "_" to "-.\u0060",
        )),
    )
}

internal fun String.validSetName() = length in 1..MAX_SET_NAME && trim() == this &&
    none { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' } &&
    any { !it.isWhitespace() && it.category != CharCategory.FORMAT } && toByteArray().decodeToString() == this

internal typealias SymbolSets = Map<String, RowConfig>

internal fun SymbolSets.nextName(): String =
    generateSequence(1) { it + 1 }.map { "Мой набор $it" }.first { name -> keys.none { it.equals(name, true) } }

internal fun SymbolSets.containsRow(row: RowConfig) = row in values || row in symbolPresets.values

internal fun SymbolSets.encodeSets() = map { (name, row) -> name + '\n' + row.encode() }.toSet()

internal fun SymbolSets.hasRoom() = size <= MAX_SETS && encodeSets().sumOf { it.toByteArray().size } <= MAX_LIBRARY_BYTES

internal fun decodeSets(values: Set<*>): SymbolSets? {
    if (values.size > MAX_SETS) return null
    val sets = sortedMapOf<String, RowConfig>(String.CASE_INSENSITIVE_ORDER)
    for (entry in values) {
        if (entry !is String) return null
        val name = entry.substringBefore('\n')
        if (!name.validSetName() || name in sets) return null
        sets[name] = RowConfig.decode(entry.substringAfter('\n', "")) ?: return null
    }
    return sets.takeIf { it.hasRoom() }
}

internal fun SharedPreferences.symbolSets(): SymbolSets? =
    decodeSets(getStringSet(SAVED_SYMBOL_ROWS, null).orEmpty())

internal fun SharedPreferences.saveSymbolSets(sets: SymbolSets) {
    val editor = edit()
    if (sets.isEmpty()) editor.remove(SAVED_SYMBOL_ROWS) else editor.putStringSet(SAVED_SYMBOL_ROWS, sets.encodeSets())
    editor.apply()
}

// A name is a target only when the user selected it or the original row identifies it uniquely.
internal fun SymbolSets.nameOf(row: RowConfig) = entries.singleOrNull { it.value == row }?.key

internal data class SetChange(val result: SymbolSets? = null, val error: String? = null)

internal fun SymbolSets.saveAs(row: RowConfig, name: String, previous: String? = null): SetChange {
    if (!name.validSetName()) return SetChange(error = if (name.length > MAX_SET_NAME)
        "Не больше $MAX_SET_NAME знаков." else "Введите название набора.")
    if (previous != null && previous !in keys) return SetChange(error = "Набор больше не существует.")
    if (keys.any { it != previous && it.equals(name, true) }) return SetChange(error = "Такое название уже есть.")
    val updated = if (previous == null) this else this - previous
    val next = updated + (name to row)
    return if (next.hasRoom()) SetChange(next) else SetChange(error = "Нет места. Удалите ненужный набор.")
}

internal data class RowApplication(
    val update: SetChange?,
    val offerBackup: Boolean,
)

// Only explicit edits to a selected personal set are written back. Switching sets is a preview.
internal fun SymbolSets.planApplication(
    applied: RowConfig,
    source: RowConfig,
    name: String?,
    draft: RowConfig,
    switched: Boolean,
): RowApplication {
    val update = if (name != null && source != draft) {
        if (this[name] == source) saveAs(draft, name, name)
        else SetChange(error = "Набор изменился. Откройте его заново.")
    } else null
    return RowApplication(update, switched && applied != draft && !containsRow(applied))
}
