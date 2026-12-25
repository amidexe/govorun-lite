// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

/** Candidate phrases scored for one boundary decision. */
internal class RussianBoundaryChoices {
    private val scores = mutableMapOf<String, Double>()
    fun add(text: String, score: Double) {
        if (score > (scores[text] ?: Double.NEGATIVE_INFINITY)) scores[text] = score
    }
    /** Resolve a close language-model comparison using an actual neighbor of the measured key. */
    fun nearbyWinner(raw: String, taps: List<List<TypedLexicon.TapOption>>, gap: Double): String? {
        if (taps.size != raw.length || scores.size < 2) return null
        val best = scores.values.maxOrNull() ?: return null
        val nearby = RussianBoundaryChoices()
        for ((text, score) in scores) {
            val word = TypedLexicon.key(text.replace(" ", ""))
            if (word.length != raw.length) continue
            val j = word.indices.firstOrNull { word[it] != raw[it] } ?: continue
            if (raw.regionMatches(j + 1, word, j + 1, raw.lastIndex - j) &&
                taps[j].any { it.letter.lowercaseChar() == raw[j] } &&
                taps[j].any { it.letter.lowercaseChar() == word[j] }) nearby.add(text, score)
        }
        return nearby.winner(maxOf(0.0, best - gap), gap)
    }

    fun winner(minimum: Double, gap: Double): String? {
        val best = scores.maxByOrNull { it.value } ?: return null
        val runnerUp = scores.asSequence().filter { it.key != best.key }.maxOfOrNull { it.value }
            ?: Double.NEGATIVE_INFINITY
        return best.key.takeIf { best.value >= minimum && best.value - runnerUp >= gap }
    }
}
