// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p

/** Rank single substitutions against the other one-edit spellings of an unlisted token. */
internal fun TypedLexicon.measuredSubstitution(
    raw: String, taps: List<List<TypedLexicon.TapOption>>, hits: RupPrefixSearch.Result,
    incumbent: String?, lexical: CenteredRuntime, wider: () -> RupPrefixSearch.Result, expired: () -> Boolean,
): String? {
    if (!hits.complete || hits.hits.size >= 24 || expired()) return null
    var first = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    var proposal: String? = null
    var bestDistance = Double.POSITIVE_INFINITY
    for (hit in hits.hits) {
        if (hit.distance != 1) continue
        val word = word(hit.id)
        val key = TypedLexicon.key(word)
        val changed = if (key.length == raw.length) raw.indices.firstOrNull { raw[it] != key[it] } else null
        val distance = changed?.takeIf { i ->
            raw.regionMatches(i + 1, key, i + 1, raw.length - i - 1) && adjacentKeys(raw[i], key[i]) == true
        }?.let { i -> taps[i].firstOrNull { it.letter.lowercaseChar() == key[i] }?.distanceSquared?.toDouble() }
        val prior = lexical.spellingPrior(key)
        val support = .47 * ln1p(hit.count.toDouble()) + .11 * prior.conversation.coerceAtMost(10.0) +
            .1 * prior.corpus.coerceAtMost(8.0)
        val score = support - if (distance != null) 2.4 * distance else 3.8
        if (score > first) {
            second = first
            first = score
            proposal = word.takeIf { hit.count >= 80 && distance != null && it.all(Char::isLowerCase) }
            bestDistance = distance ?: Double.POSITIVE_INFINITY
        } else second = maxOf(second, score)
    }
    if (proposal == null || proposal == incumbent || expired()) return null
    val strongTouch = bestDistance <= .72
    if (!strongTouch) {
        if (incumbent != null) return null
        val count = contextId(proposal)?.let(::frequency) ?: return null
        // A plausible extra ending or dropped key may explain the same taps just as well.
        if (prefixIds(proposal).any { characterCount(it) == proposal.length + 1 && 2L * frequency(it) >= count }) return null
        val alternatives = wider()
        if (!alternatives.complete || alternatives.hits.any { it.distance == 2 && it.count > 16L * count } || expired()) return null
    }
    return proposal.takeIf { first - second > if (strongTouch) .85 else 1.4 }
}
