// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln

internal const val MIN_COMMON_TAP_COUNT = 750

internal data class CommonWord(val id: Int, val chars: CharArray, val letters: Long, val score: Double)

// The prepared common-word table contains every eligible word with at least 750 observations.
// A lead of sixteen is fully checkable in that table above 12,000 observations.
private val minimumDominant = ln(12_000.0)
private val requiredLead = ln(16.0)

internal fun Array<ArrayList<CommonWord>>.dominantOmission(raw: String, letters: Long, expired: () -> Boolean,
    matches: (CharArray) -> Boolean): Int? {
    var best: CommonWord? = null
    for ((i, word) in this[raw.length + 1].withIndex()) {
        if (i and 63 == 0 && expired()) return null
        if (word.score >= minimumDominant && word.score > (best?.score ?: 0.0) &&
            (letters and word.letters.inv()).countOneBits() <= 1 &&
            (word.letters and letters.inv()).countOneBits() <= 2 && matches(word.chars)) best = word
    }
    val winner = best ?: return null
    val minimum = winner.score - requiredLead
    val rows = Array(3) { IntArray(raw.length + 1) }
    for (length in raw.length - 2..raw.length + 2) {
        for ((i, other) in this[length].withIndex()) {
            if (i and 63 == 0 && expired()) return null
            val distance = if (other.score >= minimum) 2 else 1
            if (other.id == winner.id || kotlin.math.abs(length - raw.length) > distance ||
                (letters and other.letters.inv()).countOneBits() > distance ||
                (other.letters and letters.inv()).countOneBits() > distance) continue
            if (commonEditDistance(raw, other.chars, length, rows, distance) <= distance) return null
        }
    }
    return winner.id
}

// An edit can add or remove at most one distinct letter. Transposition changes neither set.
internal fun withinLetterEdits(left: Long, right: Long, limit: Int): Boolean =
    (left and right.inv()).countOneBits() <= limit && (right and left.inv()).countOneBits() <= limit

internal fun commonEditDistance(needle: String, chars: CharArray, length: Int,
    rows: Array<IntArray>, limit: Int): Int {
    var older = rows[0]; var previous = rows[1]; var current = rows[2]
    for (j in 0..needle.length) previous[j] = j
    for (i in 1..length) {
        current[0] = i
        var minimum = i
        for (j in 1..needle.length) {
            val cost = if (chars[i - 1] == needle[j - 1]) 0 else 1
            var value = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            if (i > 1 && j > 1 && chars[i - 1] == needle[j - 2] && chars[i - 2] == needle[j - 1])
                value = minOf(value, older[j - 2] + 1)
            current[j] = value
            minimum = minOf(minimum, value)
        }
        if (minimum > limit) return limit + 1
        val spare = older; older = previous; previous = current; current = spare
    }
    return previous[needle.length]
}

/** A swap plus two nearby taps can leave no intact three-letter fragment.
 * Reuse the common-word table, even when the ordinary search found rare words. */
internal fun bestMixedTap(
    words: List<CommonWord>, raw: String, letters: Long, cost: (String) -> Int, existing: List<String>,
    expired: () -> Boolean, word: (Int) -> String, widerSearch: () -> String?,
): String? {
    val rows = Array(3) { IntArray(raw.length + 1) }
    var best: String? = null
    var bestScore = Double.NEGATIVE_INFINITY
    for ((i, candidate) in words.withIndex()) {
        if (i and 63 == 0 && expired()) return null
        if (!withinLetterEdits(letters, candidate.letters, 2)) continue
        if (commonEditDistance(raw, candidate.chars, raw.length, rows, 3) != 3) continue
        val distance = cost(String(candidate.chars))
        // Same per-letter limit as manual selection, capped at three nearby
        // substitutions (or an omission plus an extra tap and a near miss).
        if (distance > minOf(7 * raw.length, 54)) continue
        val score = 2.4 * candidate.score - distance
        if (score <= bestScore) continue
        val spelling = word(candidate.id)
        if (!spelling.all(Char::isLowerCase)) continue
        bestScore = score
        best = spelling
    }
    // The wider search only fills a vacancy, and a one-edit reading takes precedence.
    if (best == null && existing.size < 3 && raw.length >= 8 && existing.none {
            val key = TypedLexicon.key(it)
            kotlin.math.abs(key.length - raw.length) <= 1 &&
                commonEditDistance(raw, key.toCharArray(), key.length, rows, 1) <= 1
        }) return widerSearch()
    return best
}
