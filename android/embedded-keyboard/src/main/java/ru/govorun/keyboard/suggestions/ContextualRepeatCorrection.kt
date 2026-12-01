// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.ln

/** Resolve a collision between a verbatim split and an accidental repeated letter. */
internal class ContextualRepeatCorrection private constructor(
    private val dictionary: TypedLexicon,
    private val lead: Double,
    private val minimumCount: Int,
) {
    private data class Evidence(val logProbability: Double, val count: Int)
    private val corpusTotal = (0 until dictionary.size).sumOf { dictionary.frequency(it).toLong() }.toDouble() + dictionary.size

    fun replacement(
        raw: String,
        selected: String,
        history: List<String>,
        general: RussianWordContext,
        conversation: RussianWordContext,
        expired: () -> Boolean,
    ): String? {
        if (expired() || selected.none { it == ' ' } || selected.any { it == '-' }) return null
        val words = TypedLexicon.key(selected).split(' ')
        if (words.joinToString("") != raw) return null
        val repeated = dictionary.repeatedLetterCorrection(raw, expired) ?: return null
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        val last = history.lastOrNull()?.let(dictionary::contextId) ?: return null
        val single = listOf(TypedLexicon.key(repeated))
        val generalRepeat = probability(general, first, last, single)
        val dialogRepeat = probability(conversation, first, last, single)
        if (maxOf(generalRepeat.count, dialogRepeat.count) < minimumCount || expired()) return null
        val generalSplit = probability(general, first, last, words)
        val dialogSplit = probability(conversation, first, last, words)
        return repeated.takeIf {
            minOf(generalRepeat.logProbability - generalSplit.logProbability,
                dialogRepeat.logProbability - dialogSplit.logProbability) >= lead && !expired()
        }
    }

    private fun probability(model: RussianWordContext, before: Int?, last: Int?, words: List<String>): Evidence {
        var older = before
        var previous = last
        var result = 0.0
        var support = 0
        for ((index, word) in words.withIndex()) {
            val id = dictionary.contextId(word)
            val prior = (if (id == null) .25 else 1.0 + dictionary.frequency(id)) / corpusTotal
            val pairTotal = previous?.let { model.following(it).values.sumOf(Int::toLong) } ?: 0L
            val tripleTotal = if (older == null || previous == null) 0L
                else model.following(older, previous).values.sumOf(Int::toLong)
            val pair = if (previous == null || id == null) 0 else model.count(previous, id)
            val triple = if (older == null || previous == null || id == null) 0 else model.count(older, id, previous)
            val p2 = (pair + 48 * prior) / (pairTotal + 48)
            val p3 = (triple + 15 * p2) / (tripleTotal + 15)
            result += ln(p3)
            if (index == 0) support = maxOf(pair, triple)
            older = previous
            previous = id
        }
        return Evidence(result, support)
    }

    companion object {
        fun load(stream: InputStream, dictionary: TypedLexicon): ContextualRepeatCorrection? = try {
            val input = DataInputStream(stream)
            if (input.readInt() != 0x43524331) null else {
                val lead = input.readDouble()
                val count = input.readInt()
                if (lead.isFinite() && count >= 1 && input.read() == -1) ContextualRepeatCorrection(dictionary, lead, count)
                else null
            }
        } catch (_: IOException) {
            null
        }
    }
}
