// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.util.Locale
import kotlin.math.ln

internal fun TypedLexicon.sharesInflectionalStem(raw: String, lemma: Int): Boolean {
    val base = word(lemma)
    val stem = raw.dropLast(1)
    return (base.length == raw.length && base.startsWith(stem) && base.last() in "аяоеьй") ||
        (raw.length >= 5 && base == stem)
}

/** A rejected phrase may still be a one-key miss, including a diagonal on the active Russian layout. */
internal fun TypedLexicon.uniqueAdjacentWord(raw: String, taps: List<List<TypedLexicon.TapOption>>,
    search: RupPrefixSearch.Result): String? {
    if (!search.complete || search.hits.size >= 24) return null
    var winner: Int? = null
    for (hit in search.hits) {
        if (hit.distance != 1 || characterCount(hit.id) != raw.length) continue
        // Both spellings of the dotted vowel use the same physical key.
        val key = TypedLexicon.key(word(hit.id))
        val index = raw.indices.singleOrNull { raw[it] != key[it] } ?: continue
        if (adjacentKeys(raw[index], key[index]) != true) continue
        if (taps[index].none { it.letter.lowercaseChar() == raw[index] }) return null
        if (winner != null) return null
        winner = hit.id
    }
    return winner?.takeIf { frequency(it) >= MIN_ATTESTED_EDGE_COUNT && word(it).all(Char::isLowerCase) }?.let(::word)
}

/** Only a measured neighbor that leaves exactly one grammatically compatible spelling can win. */
internal fun TypedLexicon.singleNeighborEnding(raw: String, taps: List<TypedLexicon.TapOption>,
    matches: (Int) -> Boolean): Int? {
    if (raw.length !in 4..14 || taps.isEmpty() || contextId(raw) != null) return null
    val last = raw.last()
    if (taps.none { it.letter.lowercaseChar() == last }) return null
    val stem = raw.dropLast(1)
    var winner: Int? = null
    for (tap in taps) {
        val letter = tap.letter.lowercaseChar()
        if (letter == last || adjacentKeys(last, letter) != true) continue
        val id = contextId(stem + letter) ?: continue
        if (!matches(id)) continue
        if (winner != null && winner != id) return null
        winner = id
    }
    return winner?.takeIf { frequency(it) >= MIN_ATTESTED_EDGE_COUNT && word(it).all(Char::isLowerCase) }
}

/** Avoid dropping a deliberate initial from a name. Keep the usual typo paths
 * for a duplicated key, a swap, an omitted key and an adjacent extra tap. */
internal fun TypedLexicon.allowsEnglishInitialEdit(
    typed: String, proposed: String, firstNeighbor: Char?,
): Boolean {
    if (typed.length < 4 || proposed.isEmpty()) return true
    val from = typed.first().lowercaseChar()
    val to = proposed.first().lowercaseChar()
    if (from == to || firstNeighbor?.lowercaseChar() == to) return true
    if (typed.length < proposed.length) return proposed.endsWith(typed, ignoreCase = true)
    if (typed.length > proposed.length) {
        return typed.length == proposed.length + 1 && typed.first().isLowerCase() &&
            horizontalNeighborDirection(from, to) != null && typed.endsWith(proposed, ignoreCase = true)
    }
    if (typed[1].lowercaseChar() == to && proposed[1].lowercaseChar() == from &&
        typed.regionMatches(2, proposed, 2, typed.length - 2, ignoreCase = true)) return true
    if (adjacentKeys(from, to) == true) return true
    // A distant first-key substitution is weak evidence when the letters already
    // formed a dictionary prefix right up to the final tap.
    return typed.first().isLowerCase() && prefixIds(typed.dropLast(1)).isEmpty()
}

private data class NearbyKey(val position: Int, val letter: Char, val cost: Double)

private fun nearbyKeys(surface: String, literal: String, taps: List<List<TypedLexicon.TapOption>>): List<NearbyKey> =
    buildList {
        for ((position, options) in taps.withIndex()) {
            if (position == 0 && surface.first().isUpperCase()) continue
            val pressed = literal[position]
            val distance = options.firstOrNull { it.letter.lowercaseChar() == pressed }?.distanceSquared ?: continue
            if (distance < .10f) continue
            for (option in options) {
                val letter = option.letter.lowercaseChar()
                val delta = (option.distanceSquared - distance).coerceAtLeast(0f)
                if (letter != pressed && option.distanceSquared <= .72f && delta <= .36f) {
                    add(NearbyKey(position, letter, .45 + 4.5 * delta))
                }
            }
        }
    }

/** Try one or two substitutions supported by the positions of the original touches. */
internal fun TypedLexicon.tapCorrection(surface: String, taps: List<List<TypedLexicon.TapOption>>,
    expired: () -> Boolean): String? {
    if (surface.length !in 4..24 || taps.size != surface.length || expired()) return null
    val literal = surface.lowercase(Locale.ROOT)
    if (literal.length != taps.size || contextId(literal) != null) return null
    val nearby = nearbyKeys(surface, literal, taps)
    if (nearby.isEmpty() || nearby.size > 12) return null
    val spelling = literal.toCharArray()
    var best: String? = null
    var bestScore = Double.NEGATIVE_INFINITY
    var secondScore = Double.NEGATIVE_INFINITY
    fun consider(cost: Double) {
        val id = id(String(spelling)) ?: return
        val count = frequency(id)
        if (count < MIN_COMMON_TAP_COUNT) return
        val word = word(id)
        if (word.any { !it.isLowerCase() }) return
        val score = .8 * ln(count.toDouble()) - cost
        if (score > bestScore) {
            secondScore = bestScore
            bestScore = score
            best = word
        } else if (score > secondScore) {
            secondScore = score
        }
    }
    for ((index, first) in nearby.withIndex()) {
        if (expired()) return null
        spelling[first.position] = first.letter
        consider(first.cost)
        for (secondIndex in index + 1 until nearby.size) {
            val second = nearby[secondIndex]
            if (second.position == first.position || first.cost + second.cost > 2.6) continue
            if (expired()) return null
            spelling[second.position] = second.letter
            consider(first.cost + second.cost)
            spelling[second.position] = literal[second.position]
        }
        spelling[first.position] = literal[first.position]
    }
    return best?.takeIf { bestScore - secondScore >= .6 && !expired() }
}

// Same evidence floor used for adjacent-pair substitutions in the Russian ranker.
internal const val MIN_ATTESTED_EDGE_COUNT = 32

/** For an unknown word, compare spellings reachable through distinct touches near key borders.
 * One-key readings and names can veto a multi-key correction, even if they cannot win it. */
internal fun TypedLexicon.multipleEdgeCorrection(surface: String, raw: String,
    taps: List<List<TypedLexicon.TapOption>>, allowed: () -> Boolean, expired: () -> Boolean,
    corroborated: (String) -> Boolean = { false }): String? {
    if (raw.length !in 4..14 || taps.size != raw.length || surface.drop(1).any(Char::isUpperCase) || expired()) return null
    val nearby = nearbyKeys(surface, raw, taps)
    if (nearby.size !in 2..12 || nearby.first().position == nearby.last().position) return null
    if (taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == raw[i] } } || !allowed()) return null
    val spelling = raw.toCharArray()
    var best = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    val displaced = nearby.indices.count { it == 0 || nearby[it].position != nearby[it - 1].position }
    var winnerId = -1
    var winnerChanges = 0
    var completeReading = false
    fun search(start: Int, depth: Int, cost: Double) {
        for (i in start until nearby.size) {
            if (expired()) return
            val key = nearby[i]
            // Options are ordered by tap position. Each tap chooses at most one letter.
            if (spelling[key.position] != raw[key.position]) continue
            spelling[key.position] = key.letter
            val totalCost = cost + key.cost
            val changes = depth + 1
            val id = contextId(String(spelling))
            if (id != null) {
                val count = frequency(id)
                if (changes == displaced && count >= MIN_ATTESTED_EDGE_COUNT) completeReading = true
                val score = .8 * ln(count.toDouble()) - totalCost
                if (score > best) {
                    second = best
                    best = score
                    winnerId = id
                    winnerChanges = changes
                } else if (score > second) second = score
            }
            if (changes < 3) search(i + 1, changes, totalCost)
            spelling[key.position] = raw[key.position]
        }
    }
    search(0, 0, 0.0)
    if (expired() || winnerId < 0 || winnerChanges < 2 || raw.length - winnerChanges < 2 ||
        best - second < ln(3.0)) return null
    // A partial reading cannot win on frequency alone when another attested spelling
    // accounts for every displaced touch.
    if (winnerChanges != displaced && completeReading) return null
    val winner = word(winnerId)
    if (!winner.all(Char::isLowerCase)) return null
    val count = frequency(winnerId)
    if (count >= MIN_COMMON_TAP_COUNT) return winner
    return winner.takeIf {
        count >= MIN_ATTESTED_EDGE_COUNT && winnerChanges == displaced &&
            second == Double.NEGATIVE_INFINITY && corroborated(TypedLexicon.key(winner)) && !expired()
    }
}
