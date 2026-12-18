// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.InputStream

/** Recover boundaries attested in ordinary Russian dialogue, including one anchored keyboard slip. */
internal class RussianPrepositionBoundaries(input: InputStream, private val dictionary: TypedLexicon) {
    private data class Pairing(val text: String, val cut: Int, val count: Int) {
        val joined = TypedLexicon.key(text.replace(" ", ""))
    }

    private val byJoined = input.bufferedReader().useLines { lines ->
        lines.mapNotNull { row ->
            val cut = row.indexOf(' ')
            val tab = row.indexOf('\t')
            require(cut in 1..3 && tab in cut + 4..15)
            val count = row.substring(tab + 1).toInt()
            require(count >= 3)
            val second = row.substring(cut + 1, tab)
            val id = dictionary.id(second) ?: return@mapNotNull null
            if (!dictionary.word(id).all(Char::isLowerCase) || !dictionary.predictions.allows(second)) return@mapNotNull null
            Pairing(row.substring(0, tab), cut, count)
        }.groupBy(Pairing::joined).mapValues { (_, variants) ->
            variants.groupBy(Pairing::cut).values.map { choices -> choices.maxBy(Pairing::count) }
        }
    }

    fun exactCut(raw: String, minimum: Int): Int? =
        byJoined[raw]?.singleOrNull()?.takeIf { it.count >= minimum }?.cut

    private val neighbors = ('а'..'я').associateWith { key ->
        ('а'..'я').filter { it != key && dictionary.adjacentKeys(key, it) == true }
    }

    fun replacement(surface: String, raw: String, allowEdit: Boolean, expired: () -> Boolean): String? {
        if (raw.length !in 4..14 || raw.any { it !in 'а'..'я' }) return null
        byJoined[raw]?.let { variants ->
            val cut = variants.singleOrNull()?.cut ?: return null
            return surface.substring(0, cut) + " " + surface.substring(cut)
        }
        if (!allowEdit || raw.length < 6) return null
        var best: Pairing? = null
        val variant = StringBuilder(raw)
        fun consider(position: Int): Boolean {
            for (pair in byJoined[variant.toString()].orEmpty()) {
                if (position < pair.cut || pair.count < MIN_EDITED_COUNT) continue
                if (best != null && best != pair) return false
                best = pair
            }
            return true
        }
        // Keep the first letter intact. The slip must be in the word after the preposition.
        for (i in 1 until raw.length) {
            if (expired()) return null
            for (neighbor in neighbors[raw[i]].orEmpty()) {
                variant.setCharAt(i, neighbor)
                if (!consider(i)) return null
            }
            if (i < raw.lastIndex && raw[i] != raw[i + 1]) {
                variant.setCharAt(i, raw[i + 1])
                variant.setCharAt(i + 1, raw[i])
                if (!consider(i)) return null
                variant.setCharAt(i + 1, raw[i + 1])
            }
            variant.setCharAt(i, raw[i])
        }
        return best?.text
    }

    companion object {
        private const val MIN_EDITED_COUNT = 8
    }
}
