// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln

internal fun measuredShortWord(surface: String, taps: List<List<TypedLexicon.TapOption>>): String? {
    if (surface.length !in 3..6 || taps.size != surface.length) return null
    val raw = TypedLexicon.key(surface)
    return raw.takeIf { raw.all { it in 'а'..'я' } &&
        taps.indices.all { i -> taps[i].any { it.letter.lowercaseChar() == raw[i] } } }
}

/** Compare one missed interior key, optionally paired with a measured neighbouring tap,
 * against ordinary substitutions, omissions and extra taps in the same frequency table. */
internal fun shortOmittedKey(raw: String, taps: List<List<TypedLexicon.TapOption>>,
    common: Array<ArrayList<CommonWord>>, rapid: Boolean, expired: () -> Boolean): Int? {
    val costs = Array(raw.length) { index ->
        DoubleArray(32) { Double.POSITIVE_INFINITY }.also { row ->
            for (option in taps[index]) {
                val ix = option.letter.lowercaseChar() - 'а'
                if (ix in row.indices) row[ix] = 1.4 * option.distanceSquared
            }
            row[raw[index] - 'а'] = 0.0
        }
    }
    val mask = raw.fold(0L) { bits, ch -> bits or (2L shl (ch - 'а')) }
    var bestKey: CommonWord? = null
    var best = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    var eligible = false
    for (length in raw.length - 1..raw.length + 1) {
        for ((index, word) in common[length].withIndex()) {
            if (index and 63 == 0 && expired()) return null
            if ((mask and word.letters.inv()).countOneBits() > 2 || (word.letters and mask.inv()).countOneBits() > 2) continue
            val skips = when {
                length > raw.length -> word.chars.indices
                length < raw.length -> raw.indices
                else -> -1..-1
            }
            var minCost = Double.POSITIVE_INFINITY
            var interior = false
            for (skip in skips) {
                var cost = if (skip < 0) 0.0 else 1.8
                if (length < raw.length && raw.getOrNull(skip - 1) != raw[skip] && raw.getOrNull(skip + 1) != raw[skip]) {
                    // Discarding a distinct, centred physical tap needs stronger evidence than a missed key.
                    val pressed = taps[skip].firstOrNull { it.letter.lowercaseChar() == raw[skip] }
                    if (pressed != null && pressed.distanceSquared < .16f) cost += 1.5
                }
                var substitutions = 0
                for (i in 0 until minOf(length, raw.length)) {
                    val typed = if (length < raw.length && i >= skip) i + 1 else i
                    val target = word.chars[if (length > raw.length && i >= skip) i + 1 else i]
                    if (raw[typed] == target) continue
                    if (++substitutions > 1 || target !in 'а'..'я') { cost = Double.POSITIVE_INFINITY; break }
                    cost += costs[typed][target - 'а']
                    if (!cost.isFinite()) break
                }
                // Missing a key and landing on a neighbour are two independent errors.
                if (skip >= 0 && substitutions > 0) cost += 1.0
                if (cost < minCost) {
                    minCost = cost
                    interior = length > raw.length && skip in 1 until length - 1
                }
            }
            if (!minCost.isFinite()) continue
            val score = word.score - minCost
            if (score > best) {
                second = best
                best = score
                bestKey = word
                eligible = interior && word.chars.first() == raw.first()
            } else if (score > second) second = score
        }
    }
    // The prepared table omits rare words. Require a common winner at both cadences.
    return bestKey?.takeIf { eligible && !expired() && it.score >= ln(if (rapid) 6000.0 else 12000.0) &&
        best - second >= ln(if (rapid) 2.5 else 3.5) }?.id
}

