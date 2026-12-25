package com.govorun.lite.keyboard

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.lang.ref.Reference
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.PriorityQueue
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import org.json.JSONObject
import ru.govorun.keyboard.suggestions.EmbeddedRussianRanker
import ru.govorun.keyboard.suggestions.RussianRankedWord

internal class RussianMaskedRanker private constructor(private val context: Context) : EmbeddedRussianRanker {
    @Volatile private var model: Model? = null
    private var attempted = false
    private val requests = IntArray(3)
    private val completed = IntArray(3)
    private val causalCompletions = IntArray(3)
    private val baselines = IntArray(3)
    private var reusedNextWordContext = 0

    override fun prepare() {
        if (attempted) return
        attempted = true
        try {
            model = Model(context)
            Log.i(TAG, "Masked suggestion model ready")
        } catch (_: Exception) {
            Log.w(TAG, "Masked suggestion model unavailable")
        }
    }

    override fun prepareHistory(history: String) {
        try {
            model?.prepareHistory(history)
        } catch (_: Exception) {
            close()
            Log.w(TAG, "Masked suggestion prefetch failed")
        }
    }

    override fun rankCachedPrefix(history: String, prefix: String, native: List<String>): List<String>? =
        model?.rankCachedPrefix(history, prefix, native)

    override fun rank(history: String, prefix: String, native: List<RussianRankedWord>,
        causal: List<RussianRankedWord>, attested: List<String>, attestedContextWords: Int, useMnnWeights: Boolean,
        baselineReady: (List<String>) -> Unit, current: () -> Boolean): List<String>? {
        prepare()
        if (!current()) return null
        val mode = prefix.length.coerceAtMost(2)
        val started = SystemClock.uptimeMillis()
        requests[mode]++
        if (mode == 0 && model?.hasHistory(history) == true) reusedNextWordContext++
        return try {
            model?.rank(history, prefix, native, causal, attested, attestedContextWords, useMnnWeights,
                baselineReady = { words ->
                    baselines[mode]++
                    baselineReady(words)
                }, current = current).also { words ->
                if (words != null && current()) {
                    completed[mode]++
                    if (causal.isNotEmpty()) causalCompletions[mode]++
                }
                if (requests[mode] % 24 == 0) {
                    Log.i(TAG, "mode=$mode completed=${completed[mode]}/${requests[mode]} causal=${causalCompletions[mode]} baselines=${baselines[mode]} reusedNextWordContext=$reusedNextWordContext lastMs=${SystemClock.uptimeMillis() - started}")
                }
            }
        } catch (_: Exception) {
            close()
            Log.w(TAG, "Masked suggestion inference failed")
            null
        }
    }

    override fun close() {
        model?.close()
        model = null
    }

    private class Model(context: Context) : AutoCloseable {
        private val tokenizer = context.assets.open("$DIRECTORY/tokenizer.bin").use {
            RussianMaskTokenizer(it.readBytes())
        }
        private val compactLexicon = context.assets.list(DIRECTORY)?.contains("compact-lexicon.tsv") == true
        private val lexicon = context.assets.open(
            "$DIRECTORY/" + if (compactLexicon) "compact-lexicon.tsv" else "lexicon.tsv",
        ).bufferedReader().useLines { lines ->
            lines.map { line ->
                val separator = line.indexOf('\t')
                WordToken(line.substring(0, separator), line.substring(separator + 1).toInt())
            }.toList()
        }
        private val weights = readWeights(context, "weights.json")
        private val withCausal = if (context.assets.list(DIRECTORY)?.contains("weights-causal.json") == true)
            readWeights(context, "weights-causal.json") else null
        private val withMnn = if (context.assets.list(DIRECTORY)?.contains("weights-mnn.json") == true)
            readWeights(context, "weights-mnn.json").first() else null
        private val modelBytes = context.assets.openFd("$DIRECTORY/$MODEL").use { asset ->
            asset.createInputStream().use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
            }
        }
        private val env = OrtEnvironment.getEnvironment()
        private val session = OrtSession.SessionOptions().use { options ->
            // This ORT asset already contains the extended CPU graph optimizations.
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            options.setIntraOpNumThreads(3)
            options.setInterOpNumThreads(1)
            // Idle suggestion threads share the CPU with the live swipe decoder.
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.use_ort_model_bytes_directly", "1")
            options.addConfigEntry("session.use_ort_model_bytes_for_initializers", "1")
            env.createSession(modelBytes, options)
        }
        @Volatile private var cached: History? = null
        @Volatile private var prepared: History? = null

        private data class History(val text: String, val ids: IntArray, val scores: FloatArray)
        private data class WordToken(val word: String, val id: Int)
        private data class MaskInput(val ids: IntArray, val position: Int) {
            override fun equals(other: Any?) = other is MaskInput &&
                position == other.position && ids.contentEquals(other.ids)

            override fun hashCode() = 31 * ids.contentHashCode() + position
        }
        private data class PieceTask(val word: String, val target: Int, val size: Int, val input: MaskInput)
        private data class SourceScore(val rank: Double, val relative: Double)

        private fun availableHistory(text: String) =
            cached?.takeIf { it.text == text } ?: prepared?.takeIf { it.text == text }

        fun hasHistory(text: String): Boolean = availableHistory(text) != null

        fun prepareHistory(text: String) {
            // Ranking the word being typed may still use the previous history.
            prepared = availableHistory(text) ?: calculateHistory(text)
        }

        fun rankCachedPrefix(history: String, prefix: String, native: List<String>): List<String>? {
            // Use the same context as the last Space prediction. The typed path never waits for ONNX.
            val scores = availableHistory(history)?.scores ?: return null
            val nativeWeight = if (prefix.length == 3) 0.65 else .35
            return combineRankedWords(candidates(prefix, scores), native, nativeWeight)
        }

        private fun history(text: String): History =
            (availableHistory(text) ?: calculateHistory(text)).also { cached = it }

        private fun calculateHistory(text: String): History {
            val ids = intArrayOf(tokenizer.cls) + tokenizer.encode(text).takeLast(72).toIntArray()
            val input = MaskInput(ids + intArrayOf(tokenizer.mask, tokenizer.sep), ids.size)
            return History(text, ids, run(listOf(input)).single())
        }

        fun rank(history: String, prefix: String, native: List<RussianRankedWord>,
            causal: List<RussianRankedWord>, attested: List<String>, attestedContextWords: Int, useMnnWeights: Boolean,
            baselineReady: (List<String>) -> Unit, current: () -> Boolean): List<String>? {
            val isNextWord = prefix.isEmpty() && native.isEmpty() && causal.isEmpty()
            // Scoring arbitrary token sequences needs the model's full output distribution.
            if (compactLexicon && !isNextWord) return null
            val context = history(history)
            if (!current()) return null
            val rootScores = context.scores
            val masked = candidates(prefix, rootScores)
            if (isNextWord) {
                return combineRankedWords(masked, attested)
            }
            val nativeWords = native.map { key(it.word) }
            val additionalWords = if (prefix.length >= 2) {
                val nativeSet = nativeWords.toSet()
                causal.asSequence().map { key(it.word) }.distinct()
                    .filter { it !in nativeSet && it !in masked }.take(3).toList()
            } else emptyList()
            fun scoreWords(words: List<String>): Boolean {
                val tasks = ArrayList<PieceTask>()
                for (word in words) {
                    val pieces = tokenizer.encode(" $word")
                    if (pieces.isEmpty() || pieces.size > 5) continue
                    if (pieces.size == 1) {
                        masked.merge(word, rootScores[pieces[0]].toDouble(), ::maxOf)
                        continue
                    }
                    for (i in pieces.indices) {
                        val ids = context.ids + pieces.copyOf(i) + IntArray(pieces.size - i) { tokenizer.mask } + tokenizer.sep
                        tasks += PieceTask(word, pieces[i], pieces.size, MaskInput(ids, context.ids.size + i))
                    }
                }
                val completed = HashMap<String, Double>()
                for (part in tasks.chunked(24)) {
                    if (!current()) return false
                    // Candidate forms can share the same masked input and looked-up position.
                    val rows = LinkedHashMap<MaskInput, Int>()
                    val scoreRows = part.map { task -> rows.getOrPut(task.input) { rows.size } }
                    val output = run(rows.keys.toList())
                    for (i in part.indices) {
                        val task = part[i]
                        val score = output[scoreRows[i]][task.target] / task.size.toDouble().pow(.35)
                        completed.merge(task.word, score, Double::plus)
                    }
                }
                masked.putAll(completed)
                return current()
            }
            if (!scoreWords(nativeWords)) return null
            val first = source(native.associate { key(it.word) to it.logProbability })
            val mode = prefix.length.coerceAtMost(2)
            val third = if (withCausal == null) emptyMap() else source(causal.associate { key(it.word) to it.logProbability })
            val w = when {
                useMnnWeights && third.isNotEmpty() && withMnn != null -> withMnn
                third.isNotEmpty() && withCausal != null -> withCausal[mode]
                else -> weights[mode]
            }
            val dialogue = if (w.size == 18) LinkedHashMap<String, Int>().apply {
                attested.forEachIndexed { index, word -> putIfAbsent(key(word), index + 1) }
            } else emptyMap()
            val depth = attestedContextWords.coerceIn(0, 3) / 3.0
            fun weighted(result: SourceScore?, index: Int) = if (result == null) -4 * w[index + 2]
                else w[index] + w[index + 1] * result.rank + w[index + 2] * result.relative
            fun combined(word: String, second: Map<String, SourceScore>): Double {
                val a = first[word]
                val b = second[word]
                val base = weighted(a, 0) + weighted(b, 3) + if (a != null && b != null) w[6] else 0.0
                if (third.isEmpty()) return base
                val c = third[word]
                val refined = base + weighted(c, 7) +
                    (if (a != null && c != null) w[10] else 0.0) +
                    (if (b != null && c != null) w[11] else 0.0)
                val attestedRank = dialogue[word] ?: return refined
                return refined + w[12] + w[13] / attestedRank + w[14] * depth + w[15] * depth / attestedRank +
                    (if (c != null) w[16] else 0.0) + (if (b != null) w[17] else 0.0)
            }
            fun fused(): List<String> {
                val second = source(masked)
                return (first.keys + second.keys + third.keys + dialogue.keys)
                    .sortedWith(compareByDescending<String> { combined(it, second) }.thenBy { it }).take(24)
            }
            val baseline = fused()
            if (additionalWords.isEmpty() || !current()) return baseline
            baselineReady(baseline)
            return if (scoreWords(additionalWords)) fused() else baseline
        }

        private fun combineRankedWords(masked: Map<String, Double>, alternatives: List<String>,
            nativeWeight: Double = .35): List<String> {
            val peak = masked.values.maxOrNull() ?: return alternatives.distinctBy(::key).take(24)
            if (alternatives.isEmpty()) {
                return masked.keys.sortedWith(compareByDescending<String> { masked.getValue(it) }.thenBy { it }).take(24)
            }
            val maskedMass = masked.mapValues { (_, score) -> kotlin.math.exp(score - peak) }
            val alternativeMass = alternatives.map(::key).distinct().mapIndexed { rank, word ->
                word to 1.0 / (rank + 1).toDouble().pow(1.25)
            }.toMap()
            val maskedScale = (1.0 - nativeWeight) / maskedMass.values.sum()
            val alternativeScale = nativeWeight / alternativeMass.values.sum()
            return (maskedMass.keys + alternativeMass.keys).sortedWith(
                compareByDescending<String> { word ->
                    maskedScale * (maskedMass[word] ?: 0.0) + alternativeScale * (alternativeMass[word] ?: 0.0)
                }.thenBy { it },
            ).take(24)
        }

        private fun source(scores: Map<String, Double>): Map<String, SourceScore> {
            val ordered = scores.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            val peak = ordered.firstOrNull()?.value ?: return emptyMap()
            return ordered.mapIndexed { i, item ->
                item.key to SourceScore(1.0 / (i + 1), ((item.value - peak) / 3).coerceAtLeast(-4.0))
            }.toMap()
        }

        private fun candidates(prefix: String, scores: FloatArray): MutableMap<String, Double> {
            val lowFirst = compareBy<WordToken> { scores[it.id] }.thenByDescending { it.id }
            val best = PriorityQueue(32, lowFirst)
            val start = lexicon.binarySearch { it.word.compareTo(prefix) }.let { index ->
                if (index >= 0) index else -index - 1
            }
            for (i in start until lexicon.size) {
                val item = lexicon[i]
                if (!item.word.startsWith(prefix)) break
                if (item.word.length <= prefix.length) continue
                if (best.size < 32) best.add(item)
                else if (lowFirst.compare(item, best.peek()) > 0) {
                    best.remove()
                    best.add(item)
                }
            }
            val words = HashMap<String, Double>()
            for (item in best) words.merge(item.word, scores[item.id].toDouble(), ::maxOf)
            return words
        }

        private fun run(rows: List<MaskInput>): Array<FloatArray> {
            val width = rows.maxOf { it.ids.size }
            val shape = longArrayOf(rows.size.toLong(), width.toLong())
            val tokens = LongArray(rows.size * width) { tokenizer.pad.toLong() }
            val attention = LongArray(tokens.size)
            val positions = LongArray(rows.size)
            for ((i, row) in rows.withIndex()) {
                positions[i] = row.position.toLong()
                for (j in row.ids.indices) {
                    tokens[i * width + j] = row.ids[j].toLong()
                    attention[i * width + j] = 1L
                }
            }
            OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), shape).use { ids ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(attention), shape).use { mask ->
                    OnnxTensor.createTensor(env, LongBuffer.wrap(positions), longArrayOf(rows.size.toLong())).use { pos ->
                        session.run(mapOf("input_ids" to ids, "attention_mask" to mask, "positions" to pos)).use { result ->
                            @Suppress("UNCHECKED_CAST")
                            return (result[0].value as Array<FloatArray>).also { values ->
                                for (scores in values) logSoftmax(scores)
                            }
                        }
                    }
                }
            }
        }

        private fun logSoftmax(scores: FloatArray) {
            val peak = scores.max()
            val normalizer = peak + ln(scores.sumOf { exp((it - peak).toDouble()) })
            for (i in scores.indices) scores[i] = (scores[i] - normalizer).toFloat()
        }

        override fun close() {
            session.close()
            Reference.reachabilityFence(modelBytes)
        }
    }

    companion object {
        private const val TAG = "RussianMaskedRanker"
        private const val DIRECTORY = "keyboard-masked-1"
        private const val MODEL = "model.ort"

        fun create(context: Context): RussianMaskedRanker? =
            if (context.assets.list(DIRECTORY)?.contains(MODEL) == true) RussianMaskedRanker(context) else null

        private fun key(word: String) = word.lowercase(Locale.ROOT).replace('ё', 'е')

        private fun readWeights(context: Context, file: String): List<DoubleArray> {
            val json = JSONObject(readAsset(context, file)).getJSONObject("weights")
            return listOf("space", "one", "several").map { mode ->
                val array = json.getJSONArray(mode)
                DoubleArray(array.length(), array::getDouble)
            }
        }

        private fun readAsset(context: Context, name: String) =
            context.assets.open("$DIRECTORY/$name").bufferedReader().use { it.readText() }
    }
}
