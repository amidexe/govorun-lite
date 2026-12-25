// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.util.BitSet
import kotlin.math.abs
import kotlin.math.ln

// Keep the legacy lowercase and е/ё normalization for every vocabulary character.
internal val spellingCharacters by lazy {
    CharArray(65_536) { code -> code.toChar().lowercaseChar().let { if (it == 'ё') 'е' else it } }
}

/** Search only lengths reachable under the edit budget, with the original vocabulary as a cold fallback. */
internal class TypedSpellingSearch(private val table: RupTable, private val letterBit: (Char) -> Long) {
    @Volatile private var index: RupTable.SpellingIndex? = null

    @Synchronized fun prepare() {
        if (index == null) index = table.spellingIndex(spellingCharacters, letterBit)
    }

    /** A swapped pair preserves its letters. Two additional substitutions still
     * fit the existing two-letter filter, even outside the common vocabulary. */
    fun swappedWithSlips(raw: String, cost: (String) -> Int, excluded: BitSet, cancelled: () -> Boolean): String? {
        val prepared = index ?: return null
        // At least half the word must match exactly, plus both letters of the swap.
        if (raw.length < 8 || cancelled()) return null
        val mask = raw.fold(0L) { bits, c -> bits or letterBit(c) }
        val chars = CharArray(raw.length)
        val normalization = spellingCharacters
        var best: String? = null
        var score = Double.NEGATIVE_INFINITY
        val complete = prepared.visit(mask, raw.length, 2, cancelled, sameLength = true) { row ->
            val id = prepared.id(row)
            if (excluded[id] || table.frequency(id) < 15) return@visit
            table.decodeNormalized(id, chars, normalization)
            var changes = 0
            var swap = false
            for (i in raw.indices) {
                if (chars[i] !in 'а'..'я') return@visit
                if (chars[i] == raw[i]) continue
                if (++changes > 4) return@visit
                if (i > 0 && raw[i - 1] == chars[i] && raw[i] == chars[i - 1]) swap = true
            }
            if (!swap || changes != 4) return@visit
            val rank = 2.4 * ln(table.frequency(id).toDouble()) - cost(String(chars))
            if (rank <= score) return@visit
            val word = table.word(id)
            if (word.all(Char::isLowerCase)) {
                best = word
                score = rank
            }
        }
        return best.takeIf { complete }
    }

    fun find(needle: String, limit: Int, excluded: BitSet, cancelled: () -> Boolean): List<String>? {
        if (cancelled()) return null
        val distance = if (needle.length >= 5) 2 else 1
        val chars = CharArray(128)
        val normalization = spellingCharacters
        val rows = Array(3) { IntArray(needle.length + 1) }
        val best = IntArray(limit) { -1 }
        val scores = DoubleArray(limit) { Double.NEGATIVE_INFINITY }
        val prepared = index
        val needleMask = needle.fold(0L) { mask, char -> mask or letterBit(char) }
        fun consider(id: Int, length: Int) {
            if (excluded[id] || abs(length - needle.length) > distance) return
            table.decodeNormalized(id, chars, normalization)
            val edits = commonEditDistance(needle, chars, length, rows, distance)
            if (edits > distance) return
            val score = ln(table.frequency(id).toDouble() + 1.0) - 4 * edits
            for (rank in best.indices) {
                // Equal scores used to arrive in vocabulary order. Retain that order across length groups.
                if (score < scores[rank] || (score == scores[rank] && id >= best[rank])) continue
                best.copyInto(best, rank + 1, rank, best.lastIndex)
                scores.copyInto(scores, rank + 1, rank, scores.lastIndex)
                best[rank] = id
                scores[rank] = score
                break
            }
        }
        if (prepared != null) {
            if (!prepared.visit(needleMask, needle.length, distance, cancelled) { row ->
                    consider(prepared.id(row), prepared.length(row))
                }) return null
        } else for (id in 0 until table.size) {
            if (id % 256 == 0 && cancelled()) return null
            consider(id, table.characterCount(id))
        }
        return best.filter { it >= 0 }.map(table::word)
    }
}
