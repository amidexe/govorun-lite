// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.tanh

/** Quantized three-word context residual over the shipped word candidates. */
class NeuralContext(binary: ByteArray) {
    companion object {
        private const val WIDTH = 64
        private const val HIDDEN = 128
        // Leader and up to four challengers. See Review in routes/alignment.rs.
        internal const val REVIEW_SIZE = 5 * 3
    }

    private val vocabulary = HashMap<String, Int>()
    private val embeddings: ByteBuffer
    private val scales: FloatArray
    private val hiddenWeights: FloatArray
    private val hiddenBias: FloatArray
    private val outputWeights: FloatArray
    private val outputBias: FloatArray
    private val unknown: FloatArray

    init {
        val data = ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN)
        val magic = data.int
        require(magic == 0x31434e47 || magic == 0x32434e47) { "Neural context format" }
        val count = data.int
        require(count in 3..32770 && data.int == WIDTH && data.int == HIDDEN) { "Neural context dimensions" }
        // Keep one copy of the embeddings. Both the usual projection and the optional
        // native candidate search can read it without copying a matrix for every gesture.
        val bytes = count * (WIDTH + 4)
        embeddings = ByteBuffer.allocateDirect(bytes).apply {
            put(binary, data.position(), bytes)
            flip()
        }.asReadOnlyBuffer()
        data.position(data.position() + count * WIDTH)
        scales = FloatArray(count) { data.float }
        hiddenWeights = FloatArray(HIDDEN * 3 * WIDTH) { data.float }
        hiddenBias = FloatArray(HIDDEN) { data.float }
        outputWeights = FloatArray(WIDTH * HIDDEN) { data.float }
        outputBias = FloatArray(WIDTH) { data.float }
        if (magic == 0x32434e47) {
            for (id in 2 until count) {
                val length = data.short.toInt() and 0xffff
                require(length in 1..256) { "Neural context token size" }
                val bytes = ByteArray(length).also { data.get(it) }
                require(vocabulary.put(String(bytes, Charsets.UTF_8), id) == null) { "Duplicate neural context token" }
            }
        }
        require(!data.hasRemaining()) { "Neural context trailing bytes" }
        unknown = project(intArrayOf(1, 1, 0))
    }

    private fun project(history: IntArray): FloatArray {
        val input = FloatArray(3 * WIDTH)
        for (w in history.indices) {
            val id = history[w]
            for (j in 0 until WIDTH) input[w * WIDTH + j] = embeddings[id * WIDTH + j] * scales[id]
        }
        val hidden = FloatArray(HIDDEN) { h ->
            var x = hiddenBias[h].toDouble()
            for (j in input.indices) x += input[j] * hiddenWeights[h * input.size + j]
            // Tanh approximation of the GELU used by the reference model.
            (0.5 * x * (1 + tanh(0.7978845608028654 * (x + 0.044715 * x * x * x)))).toFloat()
        }
        return FloatArray(WIDTH) { j ->
            var x = outputBias[j].toDouble()
            for (h in hidden.indices) x += hidden[h] * outputWeights[j * HIDDEN + h]
            x.toFloat()
        }
    }

    fun boosts(history: IntArray, tokens: IntArray): DoubleArray =
        boosts(project(history), history[2], tokens)

    private fun boosts(full: FloatArray, previous: Int, tokens: IntArray): DoubleArray {
        val last = project(intArrayOf(1, 1, previous))
        return DoubleArray(tokens.size) { i ->
            val token = tokens[i]
            if (token == 0) return@DoubleArray 0.0
            var difference = 0.0
            for (j in 0 until WIDTH) difference += (full[j] - last[j]) * (embeddings[token * WIDTH + j] * scales[token])
            0.25 * difference.coerceIn(-2.0, 2.0)
        }
    }

    internal fun predict(words: List<String>): FloatArray {
        val history = intArrayOf(1, 1, 1)
        val count = minOf(words.size, history.size)
        for (i in 0 until count) history[history.size - count + i] = token(words[words.size - count + i])
        return project(history)
    }

    fun boosts(words: List<String>, candidates: List<SwipeCandidate>, limit: Int): DoubleArray =
        boosts(words, candidates, limit, predict(words))

    internal fun boosts(words: List<String>, candidates: List<SwipeCandidate>, limit: Int, full: FloatArray): DoubleArray =
        boosts(full, words.lastOrNull()?.let(::token) ?: 1, IntArray(limit) { token(candidates[it].word) })

    // The usual boost compares three words with one. For an uncertain path,
    // ask how much the actual history improves on an unknown previous word.
    // A close runner-up can veto a change even when it cannot win itself.
    internal fun review(entries: DoubleArray, history: List<String>, forecast: FloatArray?,
        words: WordIndex, pairs: ContextIndex?, row: Int, beam: DoubleArray): Int {
        if (entries.size != REVIEW_SIZE || history.isEmpty()) return -1
        val full = forecast ?: predict(history)
        var leaderLift = 0.0
        var best = Double.NEGATIVE_INFINITY
        var next = best
        var choice = -1
        var leaderScore = 0.0
        var retained = Double.NEGATIVE_INFINITY
        var chosenSupport = Double.NEGATIVE_INFINITY
        var outside = false
        val margin = 1.0
        for (i in entries.indices step 3) {
            val id = entries[i].toInt()
            if (id < 0) break
            if (id >= words.size() || !entries[i + 1].isFinite()) return -1
            val token = token(words.word(id))
            var support = 0.0
            var lift = 0.0
            if (token != 0) {
                for (j in 0 until WIDTH) {
                    val v = embeddings[token * WIDTH + j] * scales[token]
                    support += full[j] * v
                    lift += (full[j] - unknown[j]) * v
                }
            }
            if (i == 0) leaderLift = lift
            val context = (pairs?.boost(row, id) ?: 0.0) + 0.75 * lift
            val score = entries[i + 1] + context
            if (i == 0) leaderScore = score
            val credible = i > 0 && support >= 3.0 && lift > leaderLift
            val inSearch = (0 until minOf(beam.size, 32) step 2).any { beam[it].toInt() == id }
            if (inSearch && credible && score >= leaderScore + margin) {
                retained = maxOf(retained, context)
            }
            if (score > best) {
                outside = !inSearch
                chosenSupport = context
                next = best
                best = score
                choice = if (credible && entries[i + 2] == 1.0) id else -1
            } else if (score > next) next = score
        }
        // An extra route may displace a visible suggestion. If the context
        // also supports a strong candidate from the original beam, require
        // the same margin from context alone before replacing the list.
        if (outside && chosenSupport < retained + margin) return -1
        return if (best >= next + margin) choice else -1
    }

    // Query the path index with the change in predicted context relative to an unknown word.
    internal fun collect(decoder: BeamDecoder, anchor: Int, keys: FloatArray, trace: FloatArray,
        frames: FloatArray, beam: DoubleArray, forecast: FloatArray?): DoubleArray {
        // An unknown previous word gives zero lift in the small model.
        // Its text is still available to the full spelling comparison.
        val query = if (forecast == null) FloatArray(0) else FloatArray(WIDTH) { forecast[it] - unknown[it] }
        return decoder.rescueCandidates(anchor, keys, trace, frames, beam, query, embeddings)
    }

    /** Always retain the leader. A second, more expensive pass sees at most six spellings. */
    internal fun rescueChoice(data: DoubleArray, history: List<String>, forecast: FloatArray?,
        keys: FloatArray, trace: FloatArray,
        words: WordIndex, pairs: ContextIndex?, row: Int, scoreWords: ((List<String>) -> DoubleArray?)?,
        onQuery: () -> Unit, retain: (SwipeRouteChoice.Reviewed) -> Unit): Int {
        // Each record contains ID, length, log frequency, CTC, path, start, end and worst missed turn.
        val width = SwipeRouteChoice.WIDTH
        if (data.size !in (2 * width)..(85 * width) || data.size % width != 0) return -1
        val count = data.size / width
        val lift = DoubleArray(count)
        val prior = DoubleArray(count)
        for (i in 0 until count) {
            val p = i * width
            val id = data[p].toInt()
            if (id !in 0 until words.size()) return -1
            if (forecast != null) {
                val key = token(words.word(id))
                if (key > 0) {
                    var value = 0.0
                    for (j in 0 until WIDTH) {
                        val embedding = embeddings[key * WIDTH + j] * scales[key]
                        value += (forecast[j] - unknown[j]) * embedding
                    }
                    lift[i] = value
                }
            }
            prior[i] = pairs?.boost(row, id) ?: 0.0
        }
        val expanded = (scoreWords as? SwipeContextScorer)?.let { scorer ->
            { pool: IntArray, priority: DoubleArray ->
                val options = pool.map { words.word(data[it * width].toInt()) }
                onQuery()
                scorer.evaluate(SwipeReview(options, priority))
            }
        }
        return SwipeRouteChoice.choose(data, history.isNotEmpty(), lift, prior, retain, expanded,
            opening = { short, selected ->
                val bends = SwipeBends.measure(keys, trace)
                if (bends == null) selected else {
                    SwipeRouteChoice.openingChoice(data, short, lift, prior, selected) { id ->
                        val word = words.word(id)
                        openingPrior(word) - bends.cost(word)
                    }
                }
            },
        ) { short ->
            onQuery()
            scoreWords?.invoke(short.map { words.word(data[it * width].toInt()) })
        }
    }

    // Use the existing neutral projection. No previous word or additional
    // model invocation is needed at the beginning of a sentence.
    private fun openingPrior(word: String): Double {
        val key = token(word)
        if (key == 0) return 0.0
        var value = 0.0
        for (j in unknown.indices) value += unknown[j] * (embeddings[key * WIDTH + j] * scales[key])
        return .5 * (1.0 + value).coerceIn(-2.0, 3.0)
    }

    private fun token(word: String) = vocabulary[word.lowercase(Locale.ROOT)] ?: 0
}
