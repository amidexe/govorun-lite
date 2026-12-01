// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ln1p
import kotlin.math.tanh

/** Scores competing short spellings together with the literal using the previous words. */
internal class RussianContextCorrection(
    private val dictionary: TypedLexicon,
    private val context: RussianWordContext,
    private val conversation: RussianWordContext,
    bytes: ByteArray,
    private val search: RupPrefixSearch,
) {
    private val weights: FloatArray
    private val bias: FloatArray
    private val output: FloatArray
    private val means: FloatArray
    private val scales: FloatArray
    private val margin: Float
    private val channel: Map<String, Pair<Int, Double>>

    init {
        val model = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size in HEADER_SIZE..MAX_MODEL_SIZE && model.int == 0x31524353)
        require(model.int == FEATURES && model.int == HIDDEN)
        val checksum = ByteArray(32).also(model::get)
        require(checksum.contentEquals(dictionary.sha256()))
        margin = model.float
        require(margin.isFinite() && margin >= 0f)
        fun read(n: Int) = FloatArray(n) { model.float.also { require(it.isFinite()) } }
        weights = read(FEATURES * HIDDEN)
        bias = read(HIDDEN)
        output = read(HIDDEN)
        means = read(FEATURES)
        scales = read(FEATURES).also { require(it.all { scale -> scale > 0f }) }
        channel = bytes.decodeToString(model.position()).lineSequence().filter(String::isNotEmpty).associate {
            val row = it.split('\t')
            require(row.size == 5)
            val count = row[3].toInt()
            val score = row[4].toDouble()
            require(count > 0 && score.isFinite() && score >= 0.0)
            "${row[0]}/${row[1]}/${row[2]}" to (count to score)
        }
    }

    fun replacement(raw: String, history: List<String>, baseline: String?, expired: () -> Boolean): String? {
        if (expired()) return null
        var winner: String? = null
        var highest = Double.NEGATIVE_INFINITY
        var runnerUp = Double.NEGATIVE_INFINITY
        for ((word, evidence) in features(raw, history, baseline ?: raw, expired)) {
            if (expired()) return null
            val score = score(evidence)
            if (score > highest) {
                runnerUp = highest
                highest = score
                winner = word
            } else if (score > runnerUp) {
                runnerUp = score
            }
        }
        return winner?.takeIf { it != raw && highest - runnerUp >= margin }
            ?.let { dictionary.contextId(it)?.let(dictionary::word) ?: it }
    }

    private fun score(evidence: DoubleArray): Double {
        for (j in 0 until FEATURES) {
            val feature = (evidence[j] * 1000).toInt() / 1000.0
            evidence[j] = ((feature - means[j]) / scales[j]).coerceIn(-10.0, 10.0)
        }
        var score = 0.0
        for (hidden in 0 until HIDDEN) {
            var activation = bias[hidden].toDouble()
            for (j in 0 until FEATURES) {
                activation += evidence[j] * weights[j * HIDDEN + hidden]
            }
            score += tanh(activation) * output[hidden]
        }
        return score
    }

    private fun features(
        raw: String,
        history: List<String>,
        old: String,
        expired: () -> Boolean,
    ): Map<String, DoubleArray> {
        val literal = dictionary.contextId(raw)
        val previous = history.lastOrNull()?.let(dictionary::contextId)
        val before = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        val generalPairs = previous?.let { context.following(it) }.orEmpty()
        val spokenPairs = previous?.let { conversation.following(it) }.orEmpty()
        val triples = if (previous != null && before != null) context.following(before, previous) else emptyMap()
        val spokenTriples = if (previous != null && before != null) conversation.following(before, previous) else emptyMap()
        val ids = LinkedHashMap<String, Int?>()
        ids[raw] = literal
        if (old.all { it in 'а'..'я' }) {
            val spelling = TypedLexicon.key(old)
            ids[spelling] = dictionary.contextId(spelling)
        }
        val result = search.find(raw, 1, 72, 42_000, expired)
        if (!result.complete || expired()) return emptyMap()
        for (hit in result.hits) {
            val word = dictionary.word(hit.id)
            if (word.all(Char::isLowerCase)) ids.putIfAbsent(TypedLexicon.key(word), hit.id)
        }
        for (group in listOf(generalPairs, spokenPairs, triples, spokenTriples)) {
            for (id in group.keys) {
                if (expired()) return emptyMap()
                if (abs(dictionary.characterCount(id) - raw.length) > 2) continue
                val word = dictionary.word(id)
                if (word.all(Char::isLowerCase)) {
                    val key = TypedLexicon.key(word)
                    if (edits(raw, key).first <= 2.01) ids.putIfAbsent(key, id)
                }
            }
        }
        val count = literal?.let(dictionary::frequency) ?: 0
        val pairTotal = generalPairs.values.sumOf(Int::toLong)
        val tripleTotal = triples.values.sumOf(Int::toLong)
        return ids.mapValues { (word, id) ->
            if (expired()) return emptyMap()
            val (distance, cost) = edits(raw, word)
            val frequency = id?.let(dictionary::frequency) ?: 0
            val pair = generalPairs[id] ?: 0
            val tri = triples[id] ?: 0
            val dialogPair = spokenPairs[id] ?: 0
            val dialogTri = spokenTriples[id] ?: 0
            val isLiteral = word == raw
            val short = raw.length <= 3
            val head = raw.zip(word).takeWhile { it.first == it.second }.size
            val tail = raw.reversed().zip(word.reversed()).takeWhile { it.first == it.second }.size
            val p = ln1p(pair.toDouble())
            val t = ln1p(tri.toDouble())
            val f = ln1p(frequency.toDouble())
            val sharedTail = minOf(tail, minOf(raw.length, word.length) - head)
            val observed = raw.substring(head, raw.length - sharedTail)
            val intended = word.substring(head, word.length - sharedTail)
            val position = if (head == 0) "start" else if (sharedTail == 0) "end" else "inner"
            val common = channel["$intended/$observed/any"]
            val local = channel["$intended/$observed/$position"]
            val atomic = channel["$intended/$observed/atomic"]
            // Keep feature order and quantization consistent with the exported model.
            doubleArrayOf(
                flag(isLiteral), flag(word == old && !isLiteral), flag(id != null),
                distance, cost, cost / raw.length, f, f - ln1p(count.toDouble()),
                p, t, ln1p(dialogPair.toDouble()), ln1p(dialogTri.toDouble()),
                ln1p(60.0 * pair / (1 + pairTotal)), ln1p(60.0 * tri / (1 + tripleTotal)),
                abs(word.length - raw.length).toDouble(), flag(word.length == raw.length + 1),
                head.toDouble() / raw.length, tail.toDouble() / raw.length,
                flag(short && isLiteral), flag(short && id != null), if (short) cost else 0.0,
                flag(distance >= 1.99), flag(cost <= .59 && !isLiteral), flag(cost in .60..0.89 && !isLiteral),
                flag(isLiteral && count >= 1500), flag(isLiteral && count >= 50000),
                flag(isLiteral && count == 0 && raw.length <= 3), flag(isLiteral && count == 0 && raw.length > 3),
                flag(pair > 0), flag(tri > 0), flag(dialogPair > 0), flag(dialogTri > 0),
                flag(isLiteral && (pair > 0 || tri > 0 || dialogPair > 0 || dialogTri > 0)),
                ln1p((common?.first ?: 0).toDouble()), common?.second ?: 0.0,
                ln1p((local?.first ?: 0).toDouble()), local?.second ?: 0.0,
                ln1p((atomic?.first ?: 0).toDouble()), atomic?.second ?: 0.0,
                flag(history.isNotEmpty() && short), flag(isLiteral && history.isNotEmpty()),
            )
        }
    }

    private fun flag(value: Boolean) = if (value) 1.0 else 0.0

    // Weighted optimal string alignment and the corresponding edit count.
    private fun edits(raw: String, word: String): Pair<Double, Double> {
        if (raw == word) return 0.0 to 0.0
        var older = DoubleArray(word.length + 1)
        var previous = DoubleArray(word.length + 1) { 1.20 * it }
        var current = DoubleArray(word.length + 1)
        var olderEdits = IntArray(word.length + 1)
        var previousEdits = IntArray(word.length + 1) { it }
        var currentEdits = IntArray(word.length + 1)
        for (i in 1..raw.length) {
            current[0] = 1.18 * i
            currentEdits[0] = i
            val rawLetter = raw[i - 1]
            for (j in 1..word.length) {
                val letter = word[j - 1]
                val same = rawLetter == letter
                val substitution = when {
                    same -> 0.0
                    dictionary.adjacentKeys(rawLetter, letter) == true -> .55
                    else -> 1.45
                }
                var best = previous[j - 1] + substitution
                var count = previousEdits[j - 1] + if (same) 0 else 1
                val delete = previous[j] + if (i > 1 && raw[i - 2] == rawLetter) .62 else 1.18
                val insert = current[j - 1] + 1.20
                if (delete < best) {
                    best = delete
                    count = previousEdits[j] + 1
                }
                if (insert < best) {
                    best = insert
                    count = currentEdits[j - 1] + 1
                }
                if (i > 1 && j > 1 && rawLetter == word[j - 2] && raw[i - 2] == letter && older[j - 2] + .80 < best) {
                    best = older[j - 2] + .80
                    count = olderEdits[j - 2] + 1
                }
                current[j] = best
                currentEdits[j] = count
            }
            val costs = older
            older = previous
            previous = current
            current = costs
            val editCounts = olderEdits
            olderEdits = previousEdits
            previousEdits = currentEdits
            currentEdits = editCounts
        }
        return previousEdits.last().toDouble() to previous.last()
    }

    companion object {
        private const val FEATURES = 41
        private const val HIDDEN = 32
        private const val HEADER_SIZE = 48 + 4 * (FEATURES * HIDDEN + 2 * HIDDEN + 2 * FEATURES)
        private const val MAX_MODEL_SIZE = 131_072
    }
}
