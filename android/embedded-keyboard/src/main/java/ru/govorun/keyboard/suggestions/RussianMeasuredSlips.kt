// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p

/** Compare dictionary spellings against every original touch, including the alternative of fewer edits. */
internal fun RussianTapCandidates.threeMeasuredSlips(raw: String, taps: List<List<TypedLexicon.TapOption>>,
    expired: () -> Boolean, supported: (String) -> Boolean, nearer: () -> RupPrefixSearch.Result): String? {
    if (raw.length !in 5..14 || taps.size != raw.length) return null
    val costs = Array(raw.length) { FloatArray(32) { Float.POSITIVE_INFINITY } }
    for ((i, options) in taps.withIndex()) {
        val pressed = options.firstOrNull { it.letter.lowercaseChar() == raw[i] }?.distanceSquared ?: return null
        for (tap in options) {
            val letter = tap.letter.lowercaseChar() - 'а'
            if (letter in 0..31 && adjacentLetter(raw[i], letter)) {
                costs[i][letter] = (tap.distanceSquared - pressed).coerceAtLeast(0f)
            }
        }
    }
    var winner = -1
    var best = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    var runner = -1
    var third = Double.NEGATIVE_INFINITY
    var winnerCost = Double.POSITIVE_INFINITY
    var winnerWorst = Float.POSITIVE_INFINITY
    val complete = visitNeighbors(raw, expired) { id ->
        var changes = 0
        var worst = 0f
        var cost = 0.0
        for (i in raw.indices) {
            val ch = table.russianLetter(id, i)
            if (ch == raw[i]) continue
            if (++changes > 3 || ch !in 'а'..'я') return@visitNeighbors
            val extra = costs[i][ch - 'а']
            if (!extra.isFinite()) return@visitNeighbors
            worst = maxOf(worst, extra)
            cost += extra
        }
        val score = .70 * ln1p(table.frequency(id).toDouble()) - 2.5 * cost - changes * .55
        if (score > best) {
            third = second
            second = best
            runner = winner
            best = score
            winner = if (changes == 3) id else -1
            winnerCost = cost
            winnerWorst = worst
        } else if (score > second) {
            third = second
            second = score
            runner = if (changes == 3) id else -1
        } else third = maxOf(third, score)
    }
    if (!complete || winner < 0) return null
    val directed = winnerWorst <= .65f || (winnerCost <= 1.95 && winnerWorst <= .85f)
    val margin = best - second
    val frequency = table.frequency(winner)
    // Five matching letters and a clear lead can also identify a less frequent inflection.
    // A short word with three centered misses leaves little evidence of the intended spelling.
    // If the only close rival has the same stem and differs just at the last tap,
    // prefer a clearly more frequent ending. Other stems and fewer-edit rivals retain their veto.
    val distinctEnding = raw.length >= 8 && runner >= 0 && margin >= 1.0 && best - third >= 3.2 &&
        frequency >= 4L * table.frequency(runner) &&
        table.russianLetter(winner, raw.lastIndex) != raw.last() &&
        (0 until raw.lastIndex).all { table.russianLetter(winner, it) == table.russianLetter(runner, it) }
    val anchored = raw.length >= 8 && frequency >= 100 && (margin >= 3.2 || distinctEnding)
    val common = raw.length >= 7 && frequency >= 1_500 && margin >= 2.8
    if (!(directed && frequency >= 16 && margin >= 1.6) && !anchored && !common) return null
    val word = table.word(winner)
    if (!word.all(Char::isLowerCase) || !supported(word)) return null
    val competitors = nearer()
    if (!competitors.complete) return null
    for (competitor in competitors.hits) {
        if (competitor.count <= frequency * (if (directed) 3L else 1L)) continue
        // All same-length substitutions have already competed using the actual touch distances.
        // Different lengths or swaps require another alignment, so keep the existing veto for them.
        val alternative = TypedLexicon.key(table.word(competitor.id))
        if (alternative.length != raw.length || alternative.indices.count { alternative[it] != raw[it] } > competitor.distance) return null
    }
    return word.takeUnless { expired() }
}
