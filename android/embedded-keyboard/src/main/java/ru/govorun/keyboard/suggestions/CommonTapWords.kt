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
