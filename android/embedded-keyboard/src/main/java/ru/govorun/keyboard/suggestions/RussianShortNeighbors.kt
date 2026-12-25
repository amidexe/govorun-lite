// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/** Short form occurrence and comma counts. A missing table disables this fallback. */
internal class RussianShortUsage(bytes: ByteArray) {
    private val counts = IntArray(1024 + 32768) { -1 }
    init {
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 8 && bytes.size % 4 == 0 && input.int == 0x31555352) // RSU1
        while (input.hasRemaining()) {
            val key = input.short.toInt() and 65535
            require(key < counts.size && counts[key] == -1)
            counts[key] = input.short.toInt() and 65535
        }
    }

    /** -1 means fewer than five observations. Caller passes two or three normalized letters. */
    fun afterComma(word: String): Int {
        var index = 0
        for (c in word) index = index * 32 + (c - 'а')
        return counts[if (word.length == 2) index else index + 1024]
    }
}

internal data class ShortNeighborChoice(val word: String, val automatic: Boolean)

/** Additional candidates for rapid, measured taps only. Never overrides an existing decision. */
internal class RussianShortNeighbors(
    private val ranker: RussianCorrectionRanker,
    private val usage: RussianShortUsage,
    private val literals: RussianLiteralForms,
) {
    private val dictionary = ranker.dictionary
    private val context = ranker.context
    private val chat = ranker.conversation
    private val neighbors = ('а'..'я').map { key -> dictionary.russianTapNeighbors(key) }

    fun choose(raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
        rapid: Boolean, afterComma: Boolean, cancelled: () -> Boolean): ShortNeighborChoice? {
        if (!rapid || raw.length !in 2..3 || history.isEmpty() || raw.any { it !in 'а'..'я' } ||
            taps.size != raw.length || cancelled() || usage.afterComma(raw) >= 0 ||
            !ranker.absentFromLexicon(raw, verifyFragments = true, protectPlaces = true)) return null
        val last = dictionary.contextId(history.last())
        if (!afterComma && last == null) return null
        val previous = history.getOrNull(history.size - 2)?.let(dictionary::contextId)
        var best = 0.0
        var second = 0.0
        var winner = -1
        var largest = 0
        var runnerUp = 0
        var pair = 0
        var triple = 0
        for (i in raw.indices) {
            val options = taps[i]
            val pressed = options.firstOrNull { it.letter.lowercaseChar() == raw[i] } ?: return null
            if (cancelled()) return null
            for ((letter, diagonal) in neighbors[raw[i] - 'а']) {
                // A center tap can miss diagonally, beyond the normal measured radius.
                // At the edge require the actual direction to agree with the alternative.
                val alternative = options.firstOrNull { it.letter.lowercaseChar() == letter }
                val word = raw.replaceRange(i, i + 1, letter.toString())
                val id = dictionary.contextId(word) ?: continue
                val count = dictionary.frequency(id)
                if (count > largest) {
                    runnerUp = largest
                    largest = count
                } else runnerUp = maxOf(runnerUp, count)
                if (pressed.distanceSquared > .09f &&
                    (alternative == null || alternative.distanceSquared - pressed.distanceSquared > .65f)) continue
                if (!dictionary.word(id).all(Char::isLowerCase)) continue
                val bigram = if (last == null || afterComma) 0 else
                    maxOf(context.count(last, id), chat?.count(last, id) ?: 0)
                val trigram = if (last == null || previous == null || afterComma) 0 else
                    maxOf(context.count(previous, id, last), chat?.count(previous, id, last) ?: 0)
                val score = if (afterComma) {
                    usage.afterComma(word) / (if (diagonal) 4.0 else 1.0)
                } else {
                    count.toDouble().pow(.25) * (3.0 + bigram + 20.0 * trigram).pow(.8) / (if (diagonal) 2 else 1)
                }
                if (score > best) {
                    second = best
                    best = score
                    winner = id
                    pair = bigram
                    triple = trigram
                } else second = maxOf(score, second)
            }
        }
        if (winner < 0 || cancelled() || best < 2 * second || dictionary.frequency(winner) < 100_000) return null
        if (afterComma && best < 100 || !afterComma && pair < 24 && triple < 3) return null
        val reverse = dictionary.contextId(raw.reversed())?.let(dictionary::frequency) ?: 0
        val automatic = best >= 8 * second && runnerUp < 1_000 && reverse < TypedLexicon.MIN_TWO_EDIT_COUNT &&
            !literals.protectsShort(raw) && (afterComma || pair >= 100 || triple >= 3 ||
                ranker.standalone?.attestedSpelling(raw) == false)
        return ShortNeighborChoice(dictionary.word(winner), automatic)
    }
}
