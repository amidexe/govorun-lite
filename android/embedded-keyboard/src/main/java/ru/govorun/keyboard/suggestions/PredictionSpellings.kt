// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.util.BitSet
import java.util.Locale

/** Public prediction forms. The backing vocabulary keeps stable IDs for context and spelling models. */
internal class PredictionSpellings(lines: Sequence<String> = emptySequence()) {
    private val forms = lines.associate { line ->
        line.substringBefore('\t') to line.substringAfter('\t', "")
    }

    fun allows(word: String): Boolean = forms[word.lowercase(Locale.ROOT)] != ""
    fun display(word: String): String = forms[word.lowercase(Locale.ROOT)]?.ifEmpty { word } ?: word

    fun excludedIds(table: RupTable, lowerBound: (String) -> Int): BitSet = BitSet().apply {
        for ((word, ordinary) in forms) {
            val normalized = TypedLexicon.key(word)
            var id = lowerBound(normalized)
            while (id < table.size && table.compareKey(id, normalized) == 0) {
                val surface = table.word(id)
                if (surface.equals(word, ignoreCase = true) && surface != ordinary) set(id)
                id++
            }
        }
    }
}
