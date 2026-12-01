// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.abs
import kotlin.math.ln1p
import kotlin.math.roundToInt

internal fun RussianUnknownWordCorrection.lateralPair(raw: String, distances: IntRange, opposed: Boolean, language: (Int) -> Double,
    expired: () -> Boolean, rival: Double? = null): String? {
    var winner: String? = null
    var best = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    var supported = false
    val letters = raw.toCharArray()
    for (distance in distances) {
        for (leftIndex in 0 until raw.length - distance) {
            val rightIndex = leftIndex + distance
            for (direction in -1..1 step 2) {
                if (expired()) return null
                val left = dictionary.horizontalNeighbor(raw[leftIndex], direction) ?: continue
                val right = dictionary.horizontalNeighbor(raw[rightIndex], if (opposed) -direction else direction) ?: continue
                letters[leftIndex] = left
                letters[rightIndex] = right
                val option = String(letters)
                letters[leftIndex] = raw[leftIndex]
                letters[rightIndex] = raw[rightIndex]
                val id = dictionary.preferredCorrectionId(option) ?: continue
                val spelling = dictionary.word(id)
                if (!spelling.all(Char::isLowerCase)) continue
                val frequency = dictionary.frequency(id)
                val score = language(id)
                if (score > best) {
                    second = best
                    best = score
                    winner = spelling
                    val contextual = score > languageScore(frequency, 0)
                    supported = frequency >= when {
                        opposed && !contextual -> TypedLexicon.MIN_TWO_EDIT_COUNT
                        contextual -> 150
                        else -> 750
                    }
                } else if (score > second) second = score
            }
        }
    }
    return winner.takeIf { supported && best - second >= .85 && (rival == null || best - rival >= 1.4) && !expired() }
}

internal fun RussianUnknownWordCorrection.fromTaps(raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
    nearest: RupPrefixSearch.Result, expired: () -> Boolean, singleTapOnly: Boolean = false): String? {
    if (!nearest.complete || expired()) return null
    if (singleTapOnly && (nearest.hits.size < 2 || nearest.hits.any { dictionary.characterCount(it.id) > raw.length })) return null
    val last = history.lastOrNull()?.let(dictionary::contextId)
    val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
    val candidates = nearest.hits.mapTo(LinkedHashSet()) { it.id }
    if (!singleTapOnly && raw.length in 5..9) dictionary.visitFrequentOmissions(raw, expired) { id, word ->
        if ((word[0] == raw[0] && word[1] == raw[1] ||
                word.last() == raw.last() && word[word.lastIndex - 1] == raw[raw.lastIndex - 1]) &&
            omissionWithSlips(raw, word)) candidates.add(id)
    }
    val addContext: (Int, Int) -> Unit = { id, _ ->
        if (abs(dictionary.characterCount(id) - raw.length) <= 2) {
            val word = dictionary.word(id)
            if (word.first() == raw.first() || word.last() == raw.last()) candidates.add(id)
        }
    }
    if (!singleTapOnly && last != null) {
        if (!context.visitFollowing(last, null, 12, expired, addContext) ||
            conversation?.visitFollowing(last, null, 12, expired, addContext) == false) return null
        if (first != null) {
            if (!context.visitFollowing(first, last, 3, expired, addContext) ||
                conversation?.visitFollowing(first, last, 3, expired, addContext) == false) return null
        }
    }
    if (candidates.isEmpty() || expired()) return null
    val alignmentCost = alignmentCost(raw, taps)
    val budget = minOf(55, raw.length * 8)
    var best: String? = null
    var bestScore = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    var bestCost = 0
    var bestMixed = false
    var bestSupport = 0L
    var bestFrequency = 0
    for (id in candidates) {
        if (expired()) return null
        val surface = dictionary.word(id)
        if (!surface.all(Char::isLowerCase) || abs(raw.length - surface.length) > 2) continue
        val word = TypedLexicon.key(surface)
        if (word.any { it !in 'а'..'я' }) continue
        val mixed = word.length == raw.length + 1 && omissionWithSlips(raw, word.toCharArray())
        val cost = minOf(alignmentCost(word), bracketedTapCost(raw, word))
        if (cost > budget + 12) continue
        val freq = dictionary.frequency(id)
        val support = if (last == null) 0L else maxOf(context.correctionSupport(first, last, id),
            conversation?.correctionSupport(first, last, id) ?: 0L)
        // The missed key is already charged by the alignment when its neighbor is displaced too.
        val lengthPenalty = if (mixed) 0.0 else .8 * abs(raw.length - word.length)
        val score = languageScore(freq, support) - .1 * cost - lengthPenalty
        if (score > bestScore) {
            if (best == null || TypedLexicon.key(best) != word) second = bestScore
            best = surface
            bestScore = score
            bestCost = cost
            bestMixed = mixed
            bestSupport = support
            bestFrequency = freq
        } else if (score > second && best?.let(TypedLexicon::key) != word) second = score
    }
    val winner = best ?: return null
    val target = TypedLexicon.key(winner)
    val sameSize = raw.length == target.length
    val changed = if (sameSize) raw.indices.count { raw[it] != target[it] } else 0
    if (singleTapOnly && changed != 1) return null
    val minimumFrequency = if (!sameSize && bestSupport == 0L && bestCost > 29) 750 else 150
    if (bestFrequency < minimumFrequency || target.length == raw.length + 1 && bestCost == 23) return null
    if (changed >= 3 && bestSupport == 0L && bestCost > 29) return null
    val margin = when {
        bestSupport > 0L || bestCost <= 25 || bestMixed -> .85
        sameSize && changed == 2 -> 1.05
        else -> 2.4
    }
    val allowedCost = if (bestMixed && bestFrequency >= TypedLexicon.MIN_TWO_EDIT_COUNT) budget + 11 else budget
    if (bestCost > allowedCost || bestScore - second < margin || expired()) return null
    if (changed == 1 && !competesWithDistantKey(raw, target, bestFrequency, nearest)) return null
    return winner.takeUnless { expired() }
}

/** A nearby key can beat a more frequent spelling differing at the same tap. Leave possible omissions to the word model. */
private fun RussianUnknownWordCorrection.competesWithDistantKey(raw: String, target: String, frequency: Int, nearest: RupPrefixSearch.Result): Boolean {
    val index = raw.indices.first { raw[it] != target[it] }
    if (dictionary.adjacentKeys(raw[index], target[index]) != true) return false
    var distant = false
    for (hit in nearest.hits) {
        if (hit.distance != 1) continue
        val length = dictionary.characterCount(hit.id)
        if (length == raw.length + 1) return false
        if (length != raw.length || hit.count <= frequency) continue
        val rival = TypedLexicon.key(dictionary.word(hit.id))
        if (raw.regionMatches(0, rival, 0, index) &&
            raw.regionMatches(index + 1, rival, index + 1, raw.lastIndex - index) &&
            (dictionary.squaredKeyDistance(raw[index], rival[index]) ?: 0.0) >= 4.0) distant = true
    }
    return distant
}

/** One missing interior key touches a neighboring-key slip. One other slip can occur elsewhere. */
private fun RussianUnknownWordCorrection.omissionWithSlips(raw: String, target: CharArray): Boolean {
    for (missing in 1 until target.lastIndex) {
        var slips = 0
        var besideGap = false
        for (i in raw.indices) {
            val intended = target[if (i < missing) i else i + 1]
            if (raw[i] == intended) continue
            if (++slips > 2 || dictionary.adjacentKeys(raw[i], intended) != true) {
                slips = 3
                break
            }
            if (i == missing || i + 1 == missing) besideGap = true
        }
        if (besideGap && slips <= 2) return true
    }
    return false
}

/** Two different neighboring keys straddle the intended key, with the rest of the word intact. */
private fun RussianUnknownWordCorrection.bracketedTapCost(raw: String, word: String): Int {
    if (raw.length != word.length + 1) return Int.MAX_VALUE
    for (i in word.indices) {
        val a = raw[i]
        val b = raw[i + 1]
        val intended = word[i]
        if (a != intended && b != intended && a != b &&
            raw.regionMatches(i + 2, word, i + 1, word.lastIndex - i) &&
            dictionary.adjacentKeys(a, intended) == true && dictionary.adjacentKeys(b, intended) == true) {
            val spread = dictionary.squaredKeyDistance(a, b) ?: continue
            val sum = dictionary.squaredKeyDistance(a, intended)!! + dictionary.squaredKeyDistance(b, intended)!!
            if (spread >= sum) return 13 + (2 * (2 * sum - spread)).roundToInt()
        }
        if (a != intended) break
    }
    return Int.MAX_VALUE
}

internal fun RussianUnknownWordCorrection.languageScore(frequency: Int, support: Long) =
    .32 * ln1p(frequency.toDouble()) + .36 * ln1p(support.toDouble()).coerceAtMost(5.0)
