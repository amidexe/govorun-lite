// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln

internal class StandaloneConsensusRescue private constructor(
    private val literalModel: StandaloneConsensusForest,
    private val replacementModel: StandaloneConsensusForest,
    private val shortRule: Rule,
    private val longRule: Rule,
    private val events: Map<Pair<String, Int>, List<Event>>,
) {
    data class Option(val word: String, val id: Int, val score: Float, val features: FloatArray)
    private data class Rule(val posterior: Double, val gap: Double, val clean: Double, val lead: Double)
    private data class Event(val after: String, val probability: Double)

    fun replacement(literal: Option, alternatives: List<Option>, expired: () -> Boolean): Int? {
        if (alternatives.isEmpty() || expired()) return null
        val raw = literal.word
        val rule = if (raw.length <= 4) shortRule else longRule
        val ranked = alternatives.sortedByDescending { it.score }.take(8)
        val scoreMax = maxOf(literal.score, ranked.first().score)
        val rawExp = exp(literal.score - scoreMax)
        val acceptedExp = ranked.map { exp(it.score - scoreMax) }
        val normalizer = alternatives.fold(rawExp) { sum, option -> sum + exp(option.score - scoreMax) }
        val normalized = acceptedExp.map { it / normalizer }
        val topFeatures = ranked[0].features
        val original = literal.features
        val relative = RELATIVE_COLUMNS.map { topFeatures[it] }.toFloatArray()
        val vector = original + relative + floatArrayOf(
            literal.score, ranked[0].score - literal.score,
            ranked.getOrNull(1)?.let { ranked[0].score - it.score } ?: 20f, rawExp / normalizer, normalized[0],
            normalized.fold(0f, Float::plus), (alternatives.size + 1).toFloat(),
            alternatives.minOf { it.features[16] }, alternatives.count { it.features[17] == 1f }.toFloat(),
            alternatives.count { it.features[26] == 1f }.toFloat(), alternatives.count { it.features[23] > 0f }.toFloat(),
        )
        val clean = literalModel.probability(vector)
        if (clean > rule.clean || expired()) return null

        var bestPosterior = Double.NEGATIVE_INFINITY
        var bestLearned: Option? = null
        for ((rank, option) in ranked.withIndex()) {
            val rival = if (rank == 0 && ranked.size > 1) ranked[1] else ranked[0]
            val difference = RELATIVE_COLUMNS.map { option.features[it] - rival.features[it] }.toFloatArray()
            val candidate = vector + option.features + difference + floatArrayOf(
                option.score - literal.score, option.score - rival.score, normalized[rank], rank.toFloat(), 0f,
            )
            val posterior = (1.0 - clean) * replacementModel.probability(candidate)
            if (posterior > bestPosterior) {
                bestPosterior = posterior
                bestLearned = option
            }
        }
        if (bestPosterior < rule.posterior || bestLearned == null ||
            bestLearned.score - literal.score < rule.lead || expired()) return null

        val basePrior = frequency(original)
        var top = Float.NEGATIVE_INFINITY
        var runner = Float.NEGATIVE_INFINITY
        var bestNoise: Option? = null
        for (option in alternatives) {
            if (expired()) return null
            val (tap, spelling) = likelihood(option.word, raw)
            val a = tap.toFloat() - EDIT_OFFSET
            val b = spelling.toFloat() - EDIT_OFFSET - .3f
            val combined = maxOf(a, b) + kotlin.math.ln1p(exp(-kotlin.math.abs(a - b)))
            val score = combined + .8f * (frequency(option.features) - basePrior)
            if (score > top) {
                runner = top
                top = score
                bestNoise = option
            } else runner = maxOf(runner, score)
        }
        val gap = if (alternatives.size == 1) 10f else top - runner
        return bestLearned.id.takeIf { bestNoise == bestLearned && gap >= rule.gap && !expired() }
    }

    // Two small dynamic programs estimate key slips and recurring spelling errors independently.
    private fun likelihood(target: String, raw: String): Pair<Double, Double> {
        val n = target.length
        val m = raw.length
        val stride = m + 1
        val tap = DoubleArray((n + 1) * stride)
        val spelling = DoubleArray(tap.size)
        tap[0] = 1.0
        spelling[0] = 1.0
        for (i in 0..n) for (j in 0..m) {
            val cursor = i * stride + j
            val a = tap[cursor]
            val b = spelling[cursor]
            if (a == 0.0 && b == 0.0) continue
            if (i < n && j < m) {
                val expected = target[i]
                val pressed = raw[j]
                val next = cursor + stride + 1
                if (expected == pressed) {
                    tap[next] += a
                    spelling[next] += b
                } else {
                    val distance = distances[expected - 'а'][pressed - 'а']
                    tap[next] += (if (distance <= 1.65) .006 * exp(-3.6 * (distance - 1.0)) else .00004) * a
                    spelling[next] += .00016 * b
                    if (i + 1 < n && j + 1 < m && target[i + 1] == pressed && raw[j + 1] == expected) {
                        tap[cursor + 2 * (stride + 1)] += .004 * a
                        spelling[cursor + 2 * (stride + 1)] += .002 * b
                    }
                }
            }
            if (i < n) {
                tap[cursor + stride] += .003 * a
                spelling[cursor + stride] += .0015 * b
            }
            if (j < m) {
                val repeat = i > 0 && target[i - 1] == raw[j]
                tap[cursor + 1] += (if (repeat) .01 else .00015) * a
                spelling[cursor + 1] += (if (repeat) .008 else .00018) * b
            }
            for (width in 0..minOf(2, n - i)) {
                val end = i + width
                val position = if (i == 0) 0 else if (end == n) 2 else 1
                for (event in events[target.substring(i, end) to position].orEmpty()) {
                    if (raw.startsWith(event.after, j)) {
                        spelling[cursor + stride * width + event.after.length] += event.probability * b
                    }
                }
            }
        }
        return ln(tap.last().coerceAtLeast(1e-30)) to ln(spelling.last().coerceAtLeast(1e-30))
    }

    companion object {
        private val RELATIVE_COLUMNS = intArrayOf(3, 5, 8, 11, 15, 16, 17, 19, 20, 23, 24, 25, 26, 27, 28, 29, 31, 45, 47)
        private val EDIT_OFFSET = ln(.006).toFloat()
        private fun frequency(values: FloatArray) = .45f * values[5] + .55f * values[8]
        private val distances = run {
            val points = buildMap {
                val offsets = doubleArrayOf(0.0, .25, .75)
                listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю").forEachIndexed { row, letters ->
                    letters.forEachIndexed { column, letter -> put(letter, column + offsets[row] to row) }
                }
            }
            Array(32) { from -> DoubleArray(32) { to ->
                val a = points['а' + from]
                val b = points['а' + to]
                if (a == null || b == null) 9.0 else hypot(a.first - b.first, (a.second - b.second).toDouble())
            } }
        }

        fun load(stream: InputStream): StandaloneConsensusRescue? = try {
            DataInputStream(stream).use { input ->
                fun forest(): StandaloneConsensusForest {
                    val size = input.readInt()
                    require(size in 1..256 * 1024)
                    val bytes = ByteArray(size)
                    input.readFully(bytes)
                    return StandaloneConsensusForest.read(ByteArrayInputStream(bytes))
                }
                fun rule() = Rule(input.readDouble(), input.readDouble(), input.readDouble(), input.readDouble())
                require(input.readInt() == 0x43525331)
                val literal = forest()
                val candidate = forest()
                require(literal.inputs == 83 && candidate.inputs == 160)
                val short = rule()
                val long = rule()
                val count = input.readInt()
                require(count in 0..3000)
                val items = HashMap<Pair<String, Int>, MutableList<Event>>()
                repeat(count) {
                    val before = input.readUTF()
                    val position = input.readUnsignedByte()
                    val after = input.readUTF()
                    val probability = input.readDouble()
                    require(before.length <= 2 && after.length <= 2 && before != after && position in 0..2
                        && probability in 0.0..0.08)
                    items.getOrPut(before to position) { ArrayList() }.add(Event(after, probability))
                }
                if (input.read() != -1) throw EOFException("Trailing consensus model data")
                StandaloneConsensusRescue(literal, candidate, short, long, items)
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
