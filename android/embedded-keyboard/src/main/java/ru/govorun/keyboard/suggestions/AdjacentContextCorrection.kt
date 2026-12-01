// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln
import kotlin.math.ln1p

/** Compare continuations of the preceding word that can be reached by the measured taps. */
internal fun adjacentContextCorrection(dictionary: TypedLexicon, general: RussianWordContext,
    conversation: RussianWordContext, previous: Int, raw: String, taps: List<List<TypedLexicon.TapOption>>,
    rapid: Boolean, expired: () -> Boolean): String? {
    var best = Double.NEGATIVE_INFINITY
    var runnerUp = Double.NEGATIVE_INFINITY
    var winner: String? = null
    val complete = general.visitFollowing(previous, null, 1, expired) { id, count ->
        if (dictionary.characterCount(id) != raw.length) return@visitFollowing
        val spelling = dictionary.word(id)
        val key = TypedLexicon.key(spelling)
        var changes = 0
        var cost = 0.0
        for (i in raw.indices) {
            if (raw[i] == key[i]) continue
            if (++changes > 2 || dictionary.adjacentKeys(raw[i], key[i]) != true) return@visitFollowing
            val tap = taps[i].firstOrNull { it.letter.lowercaseChar() == key[i] } ?: return@visitFollowing
            if (tap.distanceSquared > 1.25f) return@visitFollowing
            cost += 1.4 * tap.distanceSquared
        }
        if (changes == 0) return@visitFollowing
        val spoken = conversation.count(previous, id)
        val score = ln1p(count.toDouble()) + 0.5 * ln1p(spoken.toDouble()) +
            0.4 * ln1p(dictionary.frequency(id).toDouble()) - cost
        if (score > best) {
            runnerUp = best
            best = score
            winner = spelling.takeIf { it.all(Char::isLowerCase) && changes == 2 &&
                count >= (if (rapid) 8 else 16) && spoken >= (if (rapid) 3 else 6) }
        } else if (score > runnerUp) runnerUp = score
    }
    return winner.takeIf { complete && best - runnerUp >= ln(if (rapid) 3.0 else 5.0) }
}
