// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

internal fun String.withoutSeparators() = filterNot { it.isWhitespace() }

/** The selection is positional. Saved alternatives are owned by the glyph. */
internal class SymbolRowEditorState(val config: RowConfig) {
    val keys = requireNotNull(rowGlyphs(config.text))

    private fun update(next: List<String>, overrides: Map<String, String> = config.holds): RowConfig? {
        val text = next.joinToString("")
        // A combining sequence may join its new neighbour after a move.
        if (rowGlyphs(text) != next) return null
        return RowConfig(text, overrides.filterKeys { it in next })
    }

    fun move(from: Int, to: Int): RowConfig? {
        if (from !in keys.indices || to !in keys.indices) return null
        return update(keys.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun remove(index: Int): RowConfig? {
        if (index !in keys.indices) return null
        return update(keys.toMutableList().apply { removeAt(index) })
    }

    fun edit(index: Int, symbol: String, extra: String): RowConfig? {
        if (index !in 0..keys.size || rowGlyphs(symbol)?.size != 1) return null
        if (symbol != keys.getOrNull(index) && symbol in keys) return null
        if (extra.isNotEmpty() && holdGlyphs(extra) == null) return null
        val next = keys.toMutableList()
        if (index == next.size) next.add(symbol) else next[index] = symbol
        val overrides = if (extra.isEmpty()) config.holds - symbol else config.holds + (symbol to extra)
        return update(next, overrides)
    }
}
