// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.util.BitSet

/** Exact short-word lookups and one-edit competitors for a four-letter input. */
internal class FourLetterTapIndex(private val dictionary: TypedLexicon) {
    private val wordIds = HashMap<String, Int>()
    val words: Map<String, Int> get() = wordIds
    private val threeLetterWords = BitSet()
    private val substituted = Array(4) { BitSet() }
    private val omitted = BitSet()

    // Three or four Russian letters fit in 15 or 20 bits. Lengths have separate tables.
    private fun packed(word: String): Int {
        var key = 0
        for (letter in word) {
            if (letter !in 'а'..'я') return -1
            key = (key shl 5) or (letter - 'а')
        }
        return key
    }

    fun add(surface: String, id: Int) {
        val word = TypedLexicon.key(surface)
        when (word.length) {
            3 -> packed(word).takeIf { it >= 0 }?.let(threeLetterWords::set)
            4 -> {
                val old = wordIds[word]
                if (old == null || dictionary.frequency(id) > dictionary.frequency(old)) wordIds[word] = id
                for (i in word.indices) {
                    val key = packed(word.removeRange(i, i + 1))
                    if (key >= 0) substituted[i].set(key)
                }
            }
            5 -> for (i in word.indices) {
                val key = packed(word.removeRange(i, i + 1))
                if (key >= 0) omitted.set(key)
            }
        }
    }

    fun hasCloserWord(raw: String): Boolean {
        if (omitted[packed(raw)]) return true
        for (i in raw.indices) {
            val rest = packed(raw.removeRange(i, i + 1))
            if (threeLetterWords[rest] || substituted[i][rest]) return true
            if (i < raw.lastIndex && raw[i] != raw[i + 1]) {
                val swapped = raw.replaceRange(i, i + 2, "${raw[i + 1]}${raw[i]}")
                if (swapped in wordIds) return true
            }
        }
        return false
    }
}
