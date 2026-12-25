// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import android.util.Log
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.ln
import kotlin.math.ln1p
import ru.govorun.keyboard.ui.MAX_KEYBOARD_SUGGESTIONS

/** Fixed log scores learned from public Russian text. No inference pass on the input thread. */
internal class RussianContextRanker private constructor(
    private val data: ByteBuffer,
    private val dictionary: TypedLexicon,
    readBlock: (Int, ByteArray) -> Unit,
    private val fusion: FloatArray?,
    private val firstLetterRetrieval: FloatArray?,
    private val firstPrefixTree: RussianPrefixTree?,
    private val secondPrefixTree: RussianPrefixTree?,
    private val thirdPrefixTree: RussianPrefixTree?,
    private val nextWordPromotion: RussianPrefixTree?,
    private val firstLetterPromotion: RussianPrefixTree?,
) {
    internal val counts = RussianContextCounts(data, dictionary, readBlock)
    private val rankWeight = data.getFloat(48)
    private val baselineWeight = data.getFloat(52)
    private val lengthWeight = data.getFloat(56)
    private val missingUnigram = data.getFloat(60)
    private val unigramWeight = data.getFloat(68)
    private val prefixWeights = FloatArray(4) { data.getFloat(72 + it * Float.SIZE_BYTES) }

    fun prepare(history: List<String>, prefix: String, allowed: (String) -> Boolean): Input? {
        val matching = dictionary.prefixIds(prefix)
        if (matching.isEmpty()) return null
        val inputs = counts.evidence(history, matching, includeSkip = true)
        if (inputs.all { it == null }) return null
        return Input(prefix, inputs, expansions(inputs, prefix, allowed))
    }

    fun preparePromotion(history: List<String>, prefix: String): Promotion? {
        val model = (if (prefix.isEmpty()) nextWordPromotion else firstLetterPromotion) ?: return null
        val matching = if (prefix.isEmpty()) 0 until dictionary.size else dictionary.prefixIds(prefix)
        if (matching.isEmpty()) return null
        val sources = counts.evidence(history, matching, includeSkip = false)
        if (sources.all { it == null }) return null
        val ranked = Array(RETRIEVAL_LIMITS.size) { order ->
            sources[order]?.takeIf { it.to - it.from <= RETRIEVAL_LIMITS[order] }
                ?.mostFrequentIds(limit = 8, minimumCount = 2) ?: IntArray(0)
        }
        return Promotion(model, prefix, sources, ranked)
    }

    internal inner class Promotion(
        private val model: RussianPrefixTree,
        private val prefix: String,
        private val sources: Array<RussianContextCounts.Evidence?>,
        private val ranked: Array<IntArray>,
    ) {
        fun choose(shown: List<String>, raw: List<String>, contextual: List<String>,
            allowed: (String) -> Boolean): Pair<List<String>, List<String>>? {
            val visible = shown.indices.filterNot { prefix.isNotEmpty() && TypedLexicon.key(shown[it]) == prefix }
            val pivot = visible.getOrNull(2) ?: return null
            val inputs = FloatArray(PROMOTION_FEATURES)
            fun score(word: String, position: Int): Double {
                val id = dictionary.contextId(word) ?: return Double.NEGATIVE_INFINITY
                inputs[0] = position.toFloat()
                inputs[1] = if (position < 3) 1f else 0f
                inputs[2] = ln1p(dictionary.frequency(id).toDouble()).toFloat()
                inputs[3] = word.length.toFloat()
                inputs[4] = if (prefix.isNotEmpty() && TypedLexicon.key(word).startsWith(prefix)) 1f else 0f
                inputs[5] = 16f
                for (order in ranked.indices) {
                    val source = sources[order]
                    val count = source?.count(id) ?: 0
                    val total = source?.prefixTotal ?: 0
                    val rank = ranked[order].indexOf(id).takeIf { it >= 0 } ?: 16
                    val offset = 6 + order * 5
                    inputs[5] = minOf(inputs[5], rank.toFloat())
                    inputs[offset] = ln1p(count.toDouble()).toFloat()
                    inputs[offset + 1] = count.toFloat() / total.coerceAtLeast(1)
                    inputs[offset + 2] = ln1p(total.toDouble()).toFloat()
                    inputs[offset + 3] = rank.toFloat()
                    inputs[offset + 4] = ln1p(source?.let { it.to - it.from }?.toDouble() ?: 0.0).toFloat()
                }
                return model.score(inputs)
            }
            val current = score(raw[pivot], 2)
            if (!current.isFinite()) return null
            var best = current + model.margin
            var choice: String? = null
            var existing = -1
            val seen = visible.take(3).mapTo(HashSet()) { TypedLexicon.key(raw[it]) }
            fun consider(word: String, position: Int, index: Int) {
                if (word.length <= prefix.length || !seen.add(TypedLexicon.key(word)) ||
                    !word.all(Char::isLetter) || !allowed(word)) return
                val value = score(word, position)
                if (value <= best) return
                best = value
                choice = word
                existing = index
            }
            for (position in 3 until visible.size) {
                val index = visible[position]
                consider(raw[index], position, index)
            }
            for (ids in ranked) {
                for (id in ids) {
                    if (id < 0) break
                    val word = dictionary.word(id)
                    if (word.all(Char::isLowerCase)) consider(word, 16, -1)
                }
            }
            val promoted = choice ?: return null
            fun replace(words: List<String>, candidate: String) = words.toMutableList().apply {
                if (existing >= 0) this[existing] = this[pivot] else add(pivot + 1, this[pivot])
                this[pivot] = candidate
            }.take(MAX_KEYBOARD_SUGGESTIONS)
            val presented = if (existing >= 0) shown[existing] else dictionary.predictions.display(promoted)
            return replace(shown, presented) to replace(raw, promoted)
        }

    }

    private fun expansions(inputs: Array<RussianContextCounts.Evidence?>, prefix: String, allowed: (String) -> Boolean): List<String> {
        val (last, pair, triple, skip) = inputs
        val priorities = HashMap<Int, Double>()
        if (pair != null) {
            for (index in pair.from until pair.to) {
                val count = pair.countAt(index)
                val id = pair.word(index)
                // A rare trigram may be the only source of the inflected form.
                // Require another observation in a shorter history before adding
                // it to the pool. Leave its position to the normal ranker.
                if (count >= 2 || count == 1 && pair.to - pair.from <= MAX_KEYBOARD_SUGGESTIONS * 4 &&
                    ((last?.count(id) ?: 0) >= 2 || (skip?.count(id) ?: 0) >= 2)) {
                    priorities[id] = 3.0 + ln1p(count.toDouble())
                }
            }
        }
        if (triple != null) {
            for (index in triple.from until triple.to) {
                val count = triple.countAt(index)
                priorities.merge(triple.word(index), 4.5 + ln1p(count.toDouble()) + count.toDouble() / triple.total, ::maxOf)
            }
        }
        if (last != null) {
            for (index in last.from until last.to) {
                val count = last.countAt(index)
                if (count < 4) continue
                val id = last.word(index)
                val confirmed = (skip?.count(id) ?: 0) >= 2
                val lift = ln(count.toDouble() / last.total) - counts.unigram(id)
                if (lift < 1.7 || !confirmed && count.toDouble() / last.prefixTotal < .10) continue
                val priority = 1.5 + ln1p(count.toDouble()) + lift.coerceAtMost(8.0) / 3 + if (confirmed) 1 else 0
                priorities.merge(id, priority, ::maxOf)
            }
        }
        return priorities.entries.sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.value }.thenBy { it.key })
            .asSequence().map { dictionary.predictions.display(dictionary.word(it.key)) }
            .filter { isCompletion(it, prefix) && allowed(it) }.take(MAX_KEYBOARD_SUGGESTIONS + 6).toList()
    }

    internal inner class Input(private val prefix: String, private val sources: Array<RussianContextCounts.Evidence?>,
        private val expansions: List<String>) {

        fun refineFirstLetter(typed: String, shown: List<String>, raw: List<String>, native: List<String>,
            allowed: (String) -> Boolean): Pair<List<String>, List<String>>? {
            val retrieved = retrieveFirstLetter(typed, shown, raw, allowed)
            val model = firstPrefixTree ?: return retrieved
            return rerankWithTree(model, typed, 3, retrieved?.first ?: shown, retrieved?.second ?: raw, native, allowed)
                ?: retrieved
        }

        fun refineLaterLetters(literal: String?, shown: List<String>, raw: List<String>, native: List<String>,
            allowed: (String) -> Boolean): Pair<List<String>, List<String>>? {
            val model = (if (prefix.length == 2) secondPrefixTree else thirdPrefixTree) ?: return null
            val typed = literal?.takeIf(shown::contains)
            return rerankWithTree(model, typed, if (typed == null) 3 else 2, shown, raw, native, allowed)
        }

        private fun rerankWithTree(model: RussianPrefixTree, literal: String?, slots: Int,
            shown: List<String>, raw: List<String>, native: List<String>,
            allowed: (String) -> Boolean): Pair<List<String>, List<String>>? {
            if (native.isEmpty()) return null
            val completionSlots = shown.indices.filterNot { shown[it].equals(literal, ignoreCase = true) }
            val panel = completionSlots.take(slots)
            if (panel.size != slots || panel.any {
                    !isCompletion(shown[it], prefix) || dictionary.contextId(shown[it]) == null
                }) return null
            val shownRanks = HashMap<String, Int>(completionSlots.size)
            completionSlots.forEachIndexed { index, slot -> shownRanks.putIfAbsent(TypedLexicon.key(shown[slot]), index) }
            val nativeRanks = HashMap<String, Int>(native.size)
            native.forEachIndexed { index, word -> nativeRanks.putIfAbsent(TypedLexicon.key(word), index) }
            val inputs = FloatArray(model.inputCount)
            fun score(word: String, key: String): Double {
                val id = dictionary.contextId(word) ?: return Double.NEGATIVE_INFINITY
                val shownRank = shownRanks[key] ?: 8
                val nativeRank = nativeRanks[key] ?: 16
                inputs.fill(0f)
                inputs[0] = ln1p(shownRank.toDouble()).toFloat()
                inputs[1] = ln1p(nativeRank.toDouble()).toFloat()
                if (shownRank < slots) inputs[2] = 1f
                inputs[3] = (counts.unigram(id) / 10).toFloat()
                inputs[4] = word.length.coerceAtMost(20) / 20f
                for ((source, evidence) in sources.withIndex()) evidence?.writeFeatures(id, inputs, 5 + 2 * source)
                if (nativeRank < 8 && shownRank < 8) inputs[13] = 1f
                inputs[14] = (nativeRank - shownRank).toFloat()
                if (inputs.size > 15 && slots == 2) inputs[15] = 1f
                return model.score(inputs)
            }
            var pivot = -1
            var worst = Double.POSITIVE_INFINITY
            for ((position, index) in panel.withIndex()) {
                // Position two is the rightmost completion, including with a literal on the left.
                val slot = if (position == slots - 1) 2 else position
                if (!model.canReplace(slot)) continue
                val word = shown[index]
                val value = score(word, TypedLexicon.key(word))
                if (value.isFinite() && value < worst) {
                    pivot = index
                    worst = value
                }
            }
            if (pivot < 0) return null
            val seen = panel.mapTo(HashSet()) { TypedLexicon.key(shown[it]) }
            var best = worst + model.margin
            var challenger: String? = null
            var earlier = -1
            fun consider(word: String, index: Int) {
                val key = TypedLexicon.key(word)
                if (!isCompletion(word, prefix) || !seen.add(key)) return
                val value = score(word, key)
                if (value <= best || !allowed(word)) return
                best = value
                challenger = word
                earlier = index
            }
            for (index in completionSlots.drop(slots)) consider(shown[index], index)
            for (word in native) consider(word, -1)
            val chosen = challenger ?: return null
            fun promote(words: List<String>): List<String> {
                val updated = words.toMutableList()
                if (earlier < 0) {
                    updated.add(pivot, chosen)
                    if (slots == 2 && updated.size > MAX_KEYBOARD_SUGGESTIONS &&
                        updated.last().equals(literal, ignoreCase = true)) updated.removeAt(updated.lastIndex - 1)
                } else {
                    updated[pivot] = words[earlier]
                    updated[earlier] = words[pivot]
                }
                return updated.take(MAX_KEYBOARD_SUGGESTIONS)
            }
            return promote(shown) to promote(raw)
        }

        private fun retrieveFirstLetter(typed: String, shown: List<String>, raw: List<String>,
            allowed: (String) -> Boolean): Pair<List<String>, List<String>>? {
            val weights = firstLetterRetrieval ?: return null
            // The panel hides a lone typed letter. Keep its first two visible completions.
            val literalIndex = shown.indexOfFirst { it.equals(typed, ignoreCase = true) }
            val pivotIndex = if (literalIndex in 0..2) 3 else 2
            val pivot = shown.getOrNull(pivotIndex)?.takeIf { isCompletion(it, prefix) } ?: return null
            val pivotId = dictionary.contextId(pivot) ?: return null
            fun score(id: Int, length: Int): Double {
                var value = weights[2] * counts.unigram(id) / 10 + weights[3] * length.coerceAtMost(20) / 20.0
                for ((source, evidence) in sources.withIndex()) {
                    val offset = 4 + 2 * source
                    if (evidence != null) value += evidence.score(id, weights[offset + 1], weights[offset])
                }
                return value
            }
            val seen = shown.mapTo(HashSet(), TypedLexicon::key)
            var best = score(pivotId, pivot.length) + weights[0] + weights[1]
            var choice: String? = null
            for (source in sources) {
                for (id in source?.mostFrequentIds() ?: continue) {
                    if (id < 0) continue
                    val word = dictionary.predictions.display(dictionary.word(id))
                    if (!isCompletion(word, prefix) || !seen.add(TypedLexicon.key(word))) continue
                    val value = score(id, word.length)
                    if (value <= best || !allowed(word)) continue
                    best = value
                    choice = word
                }
            }
            val candidate = choice ?: return null
            fun promote(words: List<String>) =
                (words.take(pivotIndex) + candidate + words.drop(pivotIndex)).take(MAX_KEYBOARD_SUGGESTIONS)
            return promote(shown) to promote(raw)
        }

        fun fuse(shown: List<String>, raw: List<String>, native: List<String>,
            literal: String?, movable: (String) -> Boolean): Pair<List<String>, List<String>>? {
            val model = fusion ?: return null
            if (prefix.length !in 1..3 || shown.size < 3 || native.isEmpty()) return null
            val literalOffset = FUSION_PARAMETERS + (prefix.length - 2) * FUSION_STAGE_PARAMETERS
            val literalIndex = if (literal != null && prefix.length >= 2 &&
                model.size > FUSION_PARAMETERS && model[literalOffset] >= 0f) shown.indexOf(literal) else -1
            val offset = if (literalIndex >= 0) literalOffset else (prefix.length - 1) * FUSION_STAGE_PARAMETERS
            // The input will be moved to the left cell. Only two completions fit next to it.
            val visibleEnd = if (literalIndex >= 3) 2 else 3

            val nativeRanks = HashMap<String, Int>(native.size)
            native.forEachIndexed { index, word -> nativeRanks.putIfAbsent(TypedLexicon.key(word), index) }
            val shownKeys = shown.mapTo(HashSet(), TypedLexicon::key)
            fun score(word: String, displayedRank: Int?): Double {
                val id = dictionary.contextId(word) ?: return Double.NEGATIVE_INFINITY
                val nativeRank = nativeRanks[TypedLexicon.key(word)]
                var value = model[offset + 2] * ln1p((displayedRank ?: 8).toDouble()) +
                    model[offset + 4] * ln1p((nativeRank ?: 16).toDouble()) +
                    model[offset + 5] * counts.unigram(id) / 10 + model[offset + 6] * word.length.coerceAtMost(20) / 20.0
                if (displayedRank != null) value += model[offset + 1]
                if (nativeRank != null) value += model[offset + 3]
                for ((source, evidence) in sources.withIndex()) {
                    val evidenceOffset = offset + 7 + 2 * source
                    if (evidence != null) value += evidence.score(id, model[evidenceOffset + 1], model[evidenceOffset])
                }
                return value
            }

            // One promotion preserves the order of the other displayed suggestions.
            val firstMovable = if (prefix.length == 1) 1 else 0
            var pivot = -1
            var lowest = Double.POSITIVE_INFINITY
            for (index in firstMovable until visibleEnd) {
                val word = shown[index]
                if (!isCompletion(word, prefix) || !movable(word)) continue
                val value = score(word, index)
                if (value.isFinite() && value < lowest) {
                    lowest = value
                    pivot = index
                }
            }
            if (pivot < 0) return null
            var best = lowest + model[offset]
            var choice: String? = null
            var earlierIndex: Int? = null
            for (index in visibleEnd until shown.size) {
                val word = shown[index]
                if (!isCompletion(word, prefix) || !movable(word)) continue
                val value = score(word, index)
                if (value <= best) continue
                best = value
                choice = word
                earlierIndex = index
            }
            for (word in native) {
                if (!isCompletion(word, prefix) || !movable(word) || !shownKeys.add(TypedLexicon.key(word))) continue
                val value = score(word, null)
                if (value <= best) continue
                best = value
                choice = word
                earlierIndex = null
            }
            val selected = choice ?: return null
            val displayed = shown.toMutableList()
            val originals = raw.toMutableList()
            if (earlierIndex == null) {
                displayed[pivot] = selected
                displayed.add(visibleEnd, shown[pivot])
                originals[pivot] = selected
                originals.add(visibleEnd, raw[pivot])
                if (literalIndex >= 0 && displayed.size > MAX_KEYBOARD_SUGGESTIONS && displayed.last() == literal) {
                    displayed.removeAt(displayed.lastIndex - 1)
                    originals.removeAt(originals.lastIndex - 1)
                }
            } else {
                displayed[pivot] = selected
                displayed[earlierIndex] = shown[pivot]
                originals[pivot] = raw[earlierIndex]
                originals[earlierIndex] = raw[pivot]
            }
            return displayed.take(MAX_KEYBOARD_SUGGESTIONS) to originals.take(MAX_KEYBOARD_SUGGESTIONS)
        }

        fun rank(shown: List<String>, raw: List<String>, movable: (String) -> Boolean): Pair<List<String>, List<String>>? {
            val all = ArrayList(shown)
            val original = ArrayList(raw)
            val keys = shown.mapTo(HashSet(), TypedLexicon::key)
            for (word in expansions) {
                if (all.size >= shown.size + 6) break
                if (!movable(word) || !keys.add(TypedLexicon.key(word))) continue
                all.add(word)
                original.add(word)
            }
            val slots = all.indices.filter { isCompletion(all[it], prefix) && movable(all[it]) }
            if (slots.size < 2) return null
            val ranked = slots.map { index ->
                val word = all[index]
                val id = dictionary.contextId(word)
                var value = rankWeight * ln(index + 1.0) + lengthWeight * word.length.coerceAtMost(20) / 20.0
                if (index < shown.size) value += baselineWeight
                value += unigramWeight * (id?.let(counts::unigram) ?: missingUnigram.toDouble())
                if (id != null) {
                    for ((source, evidence) in sources.withIndex()) {
                        if (evidence != null) value += evidence.score(id, prefixWeights[source])
                    }
                }
                index to value
            }.sortedByDescending { it.second }.map { it.first }
            val order = IntArray(all.size) { it }
            for ((slot, chosen) in slots.zip(ranked)) order[slot] = chosen
            val limit = minOf(all.size, MAX_KEYBOARD_SUGGESTIONS)
            if (limit == shown.size && (0 until limit).all { order[it] == it }) return null
            return order.take(limit).map(all::get) to order.take(limit).map(original::get)
        }
    }

    companion object {
        private const val FUSION_MAGIC = 0x33535546
        private const val LITERAL_FUSION_MAGIC = 0x35535546
        private const val FUSION_STAGE_PARAMETERS = 15
        private const val FUSION_PARAMETERS = 3 * FUSION_STAGE_PARAMETERS
        private const val LITERAL_FUSION_PARAMETERS = FUSION_PARAMETERS + 2 * FUSION_STAGE_PARAMETERS
        private const val FIRST_LETTER_MAGIC = 0x31524c46
        private const val FIRST_LETTER_PARAMETERS = 12
        private const val PROMOTION_FEATURES = 21
        private val RETRIEVAL_LIMITS = intArrayOf(512, 256, 128)

        private fun isCompletion(word: String, prefix: String): Boolean =
            word.length > prefix.length && word.all { it in 'а'..'я' || it == 'ё' } &&
                TypedLexicon.key(word).startsWith(prefix)

        private fun loadFusion(assets: AssetManager): FloatArray? = try {
            val bytes = assets.open("keyboard/russian-prefix-fusion.bin").use { it.readBytes() }
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val parameters = when (bytes.size) {
                (FUSION_PARAMETERS + 1) * Int.SIZE_BYTES -> FUSION_PARAMETERS.takeIf { data.int == FUSION_MAGIC }
                (LITERAL_FUSION_PARAMETERS + 1) * Int.SIZE_BYTES ->
                    LITERAL_FUSION_PARAMETERS.takeIf { data.int == LITERAL_FUSION_MAGIC }
                else -> null
            }
            parameters?.let { count ->
                FloatArray(count) { data.float }.takeIf { weights ->
                    (0 until 3).all { weights[it * FUSION_STAGE_PARAMETERS] >= 0f } &&
                        (FUSION_PARAMETERS until count step FUSION_STAGE_PARAMETERS).all { weights[it] >= -1f } &&
                        weights.all(Float::isFinite)
                }
            }
        } catch (_: IOException) {
            null
        }

        private fun loadFirstLetterRetrieval(assets: AssetManager): FloatArray? = try {
            val bytes = assets.open("keyboard/russian-first-letter-retrieval.bin").use { it.readBytes() }
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (bytes.size != (FIRST_LETTER_PARAMETERS + 1) * Int.SIZE_BYTES || data.int != FIRST_LETTER_MAGIC) null
            else FloatArray(FIRST_LETTER_PARAMETERS) { data.float }.takeIf { weights ->
                weights[0] >= 0f && weights.all(Float::isFinite)
            }
        } catch (_: IOException) {
            null
        }

        private const val TABLE = "keyboard/russian-context-ranker.ctxrank"

        fun load(assets: AssetManager, lexicon: TypedLexicon): RussianContextRanker? = try {
            assets.openFd(TABLE).use { asset ->
                require(asset.length in RussianContextCounts.HEADER.toLong()..Int.MAX_VALUE.toLong())
                asset.createInputStream().use { source ->
                    val buffer = source.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                    RussianContextRanker(buffer.order(ByteOrder.LITTLE_ENDIAN), lexicon,
                        { offset, target -> readContextBlock(assets, TABLE, offset, target) }, loadFusion(assets), loadFirstLetterRetrieval(assets),
                        RussianPrefixTree.load(assets, "russian-first-prefix-tree.bin", 15),
                        RussianPrefixTree.load(assets, "russian-second-prefix-tree.bin", 16),
                        RussianPrefixTree.load(assets, "russian-third-prefix-tree.bin", 16),
                        RussianPrefixTree.load(assets, "russian-next-word-count-promotion.bin", PROMOTION_FEATURES),
                        RussianPrefixTree.load(assets, "russian-first-letter-count-promotion.bin", PROMOTION_FEATURES))
                }
            }
        } catch (_: FileNotFoundException) {
            null
        } catch (error: IOException) {
            Log.w("GovorunDictionary", "Context ranker unavailable", error)
            null
        } catch (error: IllegalArgumentException) {
            Log.w("GovorunDictionary", "Context ranker invalid", error)
            null
        }
    }
}
