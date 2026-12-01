// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.tanh

/** Quantized three-word context residual over the shipped word candidates. */
class NeuralContext(binary: ByteArray) {
    private companion object {
        const val WIDTH = 64
        const val HIDDEN = 128
    }

    private val vocabulary = HashMap<String, Int>()
    private val embeddings: ByteArray
    private val scales: FloatArray
    private val hiddenWeights: FloatArray
    private val hiddenBias: FloatArray
    private val outputWeights: FloatArray
    private val outputBias: FloatArray

    init {
        val data = ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN)
        val magic = data.int
        require(magic == 0x31434e47 || magic == 0x32434e47) { "Neural context format" }
        val count = data.int
        require(count in 3..32770 && data.int == WIDTH && data.int == HIDDEN) { "Neural context dimensions" }
        embeddings = ByteArray(count * WIDTH).also { data.get(it) }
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

    fun boosts(history: IntArray, tokens: IntArray): DoubleArray {
        val full = project(history)
        val last = project(intArrayOf(1, 1, history[2]))
        return DoubleArray(tokens.size) { i ->
            val token = tokens[i]
            if (token == 0) return@DoubleArray 0.0
            var difference = 0.0
            for (j in 0 until WIDTH) difference += (full[j] - last[j]) * (embeddings[token * WIDTH + j] * scales[token])
            0.25 * difference.coerceIn(-2.0, 2.0)
        }
    }

    fun boosts(words: List<String>, candidates: List<SwipeCandidate>, limit: Int): DoubleArray {
        val history = intArrayOf(1, 1, 1)
        val count = minOf(words.size, history.size)
        for (i in 0 until count) history[history.size - count + i] = token(words[words.size - count + i])
        return boosts(history, IntArray(limit) { token(candidates[it].word) })
    }

    private fun token(word: String) = vocabulary[word.lowercase(Locale.ROOT)] ?: 0
}
