// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.ln

/** Score a rejected short word using the immediately preceding words. */
internal class ShortContextFallback private constructor(
    private val dictionary: TypedLexicon,
    private val rules: List<Rule>,
) {
    private data class Rule(val mixing: Double, val lead: Double, val gap: Double, val minimum: Int, val edits: Int)
    private data class Candidate(val word: String, val edits: Int, val score: Double, val lift: Double, val count: Int)
    private val corpusTotal = (0 until dictionary.size).sumOf { dictionary.frequency(it).toLong() }.toDouble() + dictionary.size

    fun replacement(
        raw: String,
        first: Int?,
        last: Int,
        general: RussianWordContext,
        conversation: RussianWordContext,
        expired: () -> Boolean,
        collect: (((String, Float, Int) -> Unit)) -> Unit,
    ): String? {
        if (dictionary.contextId(raw) != null || expired()) return null
        val scores = linkedMapOf<String, Pair<Float, Int>>()
        collect { word, score, edits -> scores[word] = score to edits }
        val literal = scores[raw] ?: return null
        if (scores.size <= 1 || expired()) return null
        val generalPairTotal = general.following(last).values.sumOf { it.toLong() }
        val dialogPairTotal = conversation.following(last).values.sumOf { it.toLong() }
        val generalTripleTotal = first?.let { general.following(it, last).values.sumOf(Int::toLong) } ?: 0L
        val dialogTripleTotal = first?.let { conversation.following(it, last).values.sumOf(Int::toLong) } ?: 0L
        val options = linkedSetOf(raw)
        options.addAll(scores.entries.sortedByDescending { it.value.first }.take(18).map { it.key })
        val candidates = ArrayList<Candidate>(options.size)
        for (word in options) {
            if (expired()) return null
            val target = dictionary.contextId(word)
            val prior = (if (target == null) .25 else 1.0 + dictionary.frequency(target)) / corpusTotal
            val generalPair = target?.let { general.count(last, it) } ?: 0
            val dialogPair = target?.let { conversation.count(last, it) } ?: 0
            val generalTriple = if (first == null || target == null) 0 else general.count(first, target, last)
            val dialogTriple = if (first == null || target == null) 0 else conversation.count(first, target, last)
            val generalLift = lift(prior, generalPair, generalPairTotal, generalTriple, generalTripleTotal)
            val dialogLift = lift(prior, dialogPair, dialogPairTotal, dialogTriple, dialogTripleTotal)
            val (score, edits) = scores.getValue(word)
            candidates.add(Candidate(word, edits, score.toDouble(), (generalLift + dialogLift) / 2,
                maxOf(generalPair, dialogPair, generalTriple, dialogTriple)))
        }
        val rawLift = candidates.first().lift
        val alternatives = candidates.drop(1)
        var chosen: String? = null
        for (rule in rules) {
            val ranked = alternatives.sortedWith(compareByDescending<Candidate> { it.score + rule.mixing * it.lift }
                .thenByDescending { it.word })
            val winner = ranked.firstOrNull() ?: return null
            val firstScore = winner.score + rule.mixing * winner.lift
            val secondScore = ranked.getOrNull(1)?.let { it.score + rule.mixing * it.lift } ?: -30.0
            if (winner.edits > rule.edits || winner.count < rule.minimum || firstScore - secondScore < rule.gap ||
                firstScore - (literal.first.toDouble() + rule.mixing * rawLift) < rule.lead ||
                (chosen != null && chosen != winner.word)) return null
            chosen = winner.word
        }
        return chosen?.takeUnless { expired() }?.let { word ->
            dictionary.preferredCorrectionId(word)?.let(dictionary::word)
        }
    }

    private fun lift(prior: Double, pair: Int, pairTotal: Long, triple: Int, tripleTotal: Long): Double {
        val bigram = (pair + 48 * prior) / (pairTotal + 48)
        val trigram = (triple + 15 * bigram) / (tripleTotal + 15)
        return ln(trigram / prior).coerceIn(-4.5, 4.5)
    }

    companion object {
        fun load(stream: InputStream, dictionary: TypedLexicon): ShortContextFallback? = try {
            val data = DataInputStream(stream)
            if (data.readInt() != 0x43424631) null else {
                val rules = List(2) { Rule(data.readDouble(), data.readDouble(), data.readDouble(), data.readInt(), data.readInt()) }
                if (data.read() != -1 || rules.any { !it.mixing.isFinite() || !it.lead.isFinite() ||
                        !it.gap.isFinite() || it.minimum < 1 || it.edits !in 1..3 }) null
                else ShortContextFallback(dictionary, rules)
            }
        } catch (_: IOException) {
            null
        }
    }
}
