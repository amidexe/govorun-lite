// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.tanh

internal class CenteredNumericModel(source: ByteBuffer, dictionaryHash: ByteArray) {
    constructor(bytes: ByteArray, dictionaryHash: ByteArray) : this(ByteBuffer.wrap(bytes), dictionaryHash)
    private val data = source.slice().order(ByteOrder.LITTLE_ENDIAN)
    val lead: Float
    val gap: Float
    val knownPenalty: Float
    val multiEditGap: Float
    private val primary: Network
    private val secondary: Network
    private val secondaryWeight: Float
    private val ngrams = ArrayList<Index>()
    private val priors: Index

    private inner class Index(val size: Int, val start: Int, val stride: Int) {
        fun find(key: Long): Int {
            var low = 0
            var upper = size
            while (low < upper) {
                val mid = (low + upper) ushr 1
                val off = start + stride * mid
                val other = if (stride == 8) data.getInt(off).toLong() else data.getLong(off)
                if (other < key) low = mid + 1
                else if (other > key) upper = mid
                else return off + stride - if (stride == 8) 4 else 12
            }
            return -1
        }
        fun count(key: Int): Int = find(key.toLong()).let { if (it < 0) 0 else data.getInt(it) }
    }

    init {
        require(data.remaining() in 56..13_000_000)
        require(data.int == 0x35535743) // CWS5
        require(ByteArray(32).also(data::get).contentEquals(dictionaryHash))
        val featureCount = data.int
        val hiddenCount = data.int
        require(featureCount == 53 && hiddenCount == 48)
        lead = data.float
        gap = data.float
        require(data.int == 0) // Reserved.
        knownPenalty = data.float
        multiEditGap = data.float
        require(listOf(lead, gap, knownPenalty, multiEditGap).all(Float::isFinite))
        fun read(size: Int) = FloatArray(size) { data.float.also { require(it.isFinite()) } }
        fun network() = Network(read(featureCount * hiddenCount), read(hiddenCount), read(hiddenCount),
            read(featureCount), read(featureCount).also { require(it.all { value -> value > 0 }) })
        primary = network()
        fun index(stride: Int): Index {
            val count = data.int
            require(count in 0..550_000 && count.toLong() * stride <= data.remaining())
            val start = data.position()
            data.position(start + count * stride)
            return Index(count, start, stride)
        }
        repeat(8) { ngrams.add(index(8)) }
        priors = index(20)
        require(data.int == 0) // No legacy edit table.
        secondaryWeight = data.float
        require(secondaryWeight in 0f..1f)
        secondary = network()
        require(!data.hasRemaining())
    }

    data class Prior(val conversation: Double, val reference: Int, val corpus: Double)

    fun prior(word: String): Prior {
        var hash = 0xcbf29ce484222325UL.toLong()
        for (c in word) hash = (hash xor c.code.toLong()) * 0x100000001b3L
        val at = priors.find(hash and Long.MAX_VALUE)
        if (at < 0) return Prior(0.0, 0, 0.0)
        return Prior(ln1p(data.getInt(at).toDouble()), data.getInt(at + 4), ln1p(data.getInt(at + 8).toDouble()))
    }

    fun characters(word: String, frequency: Double): DoubleArray {
        val padded = "^^^$word$"
        val strengths = intArrayOf(18, 30, 24, 14)
        var sum = 0.0
        var least = 0.0
        var last = 0.0
        var missing = 0
        fun code(c: Char) = when (c) {
            '^' -> 33
            '$' -> 34
            else -> c - 'а' + 1 - if (c > 'ъ') 1 else 0
        }
        for (i in 3 until padded.length) {
            var probability = 1.0 / 34
            for (j in 0..3) {
                var context = 0
                for (k in i - j until i) context = context * 35 + code(padded[k])
                val count = ngrams[2 * j].count(35 * context + code(padded[i]))
                val total = ngrams[2 * j + 1].count(context)
                val strength = strengths[j]
                probability = (count + strength * probability) / (total + strength)
                if (j == 2 && count == 0) missing++
            }
            last = ln(probability)
            sum += last
            least = minOf(least, last)
        }
        return doubleArrayOf(sum, sum / (word.length + 1), least, last, missing.toDouble(), frequency)
    }

    private class Network(
        val weights: FloatArray, val bias: FloatArray, val output: FloatArray,
        val means: FloatArray, val scales: FloatArray,
    ) {
        fun score(input: DoubleArray): Float {
            val normal = FloatArray(means.size) { i ->
                ((input[i].toFloat() - means[i]) / scales[i]).coerceIn(-10f, 10f)
            }
            var total = 0f
            for (j in bias.indices) {
                var sum = bias[j]
                for (i in normal.indices) sum += normal[i] * weights[i * bias.size + j]
                total += tanh(sum) * output[j]
            }
            return total
        }
    }

    fun score(input: DoubleArray): Float {
        val result = primary.score(input)
        return (1f - secondaryWeight) * result + secondaryWeight * secondary.score(input)
    }
}
