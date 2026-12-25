// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Small corpus backoff model. Only candidate scores use context; it never rewrites editor text. */
internal class RussianWordContext(bytes: ByteArray, private val dictionary: TypedLexicon, collectIncoming: Boolean = true) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val bigrams: Int
    private val trigrams: Int
    private val tripleStart: Int
    private val preceding = if (collectIncoming) IntArray(dictionary.size) else null

    init {
        require(bytes.size in 52..8_388_608) { "Russian context size" }
        require(data.getInt(0) == 0x31435552 && data.getInt(4) == 1 && data.getInt(8) == dictionary.size) {
            "Russian context version"
        }
        require(bytes.copyOfRange(12, 44).contentEquals(dictionary.sha256())) { "Russian context vocabulary" }
        bigrams = data.getInt(44)
        trigrams = data.getInt(48)
        require(bigrams in 0..500_000 && trigrams in 0..500_000 &&
            52L + 12L * bigrams + 16L * trigrams == bytes.size.toLong()) { "Russian context layout" }
        tripleStart = 52 + 12 * bigrams
        for (row in 0 until bigrams) {
            val offset = 52 + row * 12
            validate(offset, 2)
            preceding?.let {
                val following = data.getInt(offset + 4)
                val sum = it[following].toLong() + data.getInt(offset + 8)
                it[following] = sum.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        for (row in 0 until trigrams) validate(tripleStart + row * 16, 3)
    }

    private fun validate(at: Int, width: Int) {
        for (slot in 0 until width) require(data.getInt(at + 4 * slot) in 0 until dictionary.size) {
            "Russian context word id"
        }
        require(data.getInt(at + 4 * width) > 0) { "Russian context count" }
    }

    fun precedingCount(id: Int): Int = preceding?.get(id) ?: 0

    fun correctionSupport(first: Int?, last: Int, target: Int): Long {
        val pair = count(last, target).toLong()
        return if (first == null) pair else maxOf(pair, 4L * count(first, target, last))
    }

    /** Check only observed continuations for a missing or extra key, without a dictionary-wide search. */
    fun supportsGap(raw: String, first: Int?, last: Int, minimum: Long, expired: () -> Boolean,
        allowSlip: Boolean): Boolean {
        if (minimum > 4L * Int.MAX_VALUE) return false
        var found = false
        fun consider(id: Int, count: Int) {
            if (found || kotlin.math.abs(dictionary.characterCount(id) - raw.length) != 1) return
            val key = TypedLexicon.key(dictionary.word(id))
            if (key.any { it !in 'а'..'я' }) return
            val longer = if (key.length > raw.length) key else raw
            val shorter = if (key.length > raw.length) raw else key
            var i = 0
            while (i < shorter.length && longer[i] == shorter[i]) i++
            found = longer.regionMatches(i + 1, shorter, i, shorter.length - i)
            // A missing character and a neighbouring key can look like two slips.
            // Check only attested continuations, without a second lexicon search.
            if (!found && allowSlip && key.length > raw.length && i < raw.length) {
                var j = i
                while (j < raw.length && raw[j] == key[j + 1]) j++
                val gapFirst = j < raw.length && dictionary.adjacentKeys(raw[j], key[j + 1]) == true &&
                    raw.regionMatches(j + 1, key, j + 2, raw.length - j - 1)
                j = i + 1
                while (j < raw.length && raw[j] == key[j]) j++
                found = gapFirst || dictionary.adjacentKeys(raw[i], key[i]) == true &&
                    raw.regionMatches(j, key, j + 1, raw.length - j)
            }
        }
        // Match correctionSupport's weighting of trigrams.
        if (first != null && !visitFollowing(first, last, ((minimum + 3) / 4).toInt(), expired, ::consider)) return false
        if (!found && minimum <= Int.MAX_VALUE) visitFollowing(last, null, minimum.toInt(), expired, ::consider)
        return found
    }

    /** A pair can survive inside the retained trigrams after its direct bigram is pruned. */
    fun attestsPair(first: Int, second: Int, minimum: Int): Boolean {
        if (count(first, second) >= minimum) return true
        val start = lowerBound(trigrams) { row ->
            val at = tripleStart + 16 * row
            val cmp = data.getInt(at).compareTo(first)
            if (cmp != 0) cmp else data.getInt(at + 4).compareTo(second)
        }
        var count = 0L
        for (row in start until trigrams) {
            val at = tripleStart + 16 * row
            if (data.getInt(at) != first || data.getInt(at + 4) != second) break
            count += data.getInt(at + 12)
            if (count >= minimum) return true
        }
        return false
    }

    fun preservesRareLiteral(raw: String, replacement: String, history: List<String>,
        forms: RussianLiteralForms?, conversation: RussianWordContext?): Boolean {
        if (forms?.protects(raw) != true || dictionary.contextId(raw) != null) return false
        val target = dictionary.contextId(replacement) ?: return true
        val last = history.lastOrNull()?.let(dictionary::contextId) ?: return true
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        val support = maxOf(correctionSupport(first, last, target), conversation?.correctionSupport(first, last, target) ?: 0L)
        // A plausible rare word needs stronger contextual evidence before it is replaced.
        return support < 64
    }

    fun hasFollowing(first: Int): Boolean {
        val start = lowerBound(bigrams) { row -> data.getInt(52 + 12 * row).compareTo(first) }
        return start < bigrams && data.getInt(52 + 12 * start) == first
    }

    /** A missing follower carries less weight when very little is known about the preceding word. */
    fun hasEstablishedFollowers(first: Int): Boolean {
        val start = lowerBound(bigrams) { row -> data.getInt(52 + 12 * row).compareTo(first) }
        if (start + 4 > bigrams || data.getInt(52 + 12 * (start + 3)) != first) return false
        var sum = 0L
        for (row in start until bigrams) {
            val at = 52 + 12 * row
            if (data.getInt(at) != first) break
            sum += data.getInt(at + 8)
            if (sum >= 128) return true
        }
        return false
    }

    /** Back off to the observed case distribution when this exact pair was pruned. */
    fun supportsLowercaseContinuation(first: Int, marked: RussianLiteralForms, needsSubject: Boolean = false): Boolean {
        val start = lowerBound(bigrams) { row -> data.getInt(52 + 12 * row).compareTo(first) }
        var types = 0
        var total = 0L
        var exceptional = 0L
        var subject = 0L
        var oblique = 0L
        for (row in start until bigrams) {
            val offset = 52 + 12 * row
            if (data.getInt(offset) != first) break
            val word = dictionary.word(data.getInt(offset + 4))
            val count = data.getInt(offset + 8)
            val spelling = TypedLexicon.key(word)
            if (!word.first().isLowerCase() || marked.isCaseMarked(spelling)) exceptional += count
            if (needsSubject) when (spelling) {
                "я", "ты", "он", "она", "оно", "мы", "вы", "они" -> subject += count
                "меня", "мне", "мной", "тебя", "тебе", "тобой", "его", "ему", "им", "ее", "ей", "ею",
                "нас", "нам", "нами", "вас", "вам", "вами", "их", "ими", "него", "нему", "нее", "ней",
                "нею", "ним", "ними", "них", "мною", "тобою" -> oblique += count
            }
            total += count
            types++
        }
        return types >= 4 && total >= 128 && exceptional * 50 <= total &&
            (!needsSubject || subject >= 64 && subject >= 4 * oblique)
    }

    fun count(first: Int, word: Int, second: Int? = null): Int {
        val width = if (second == null) 2 else 3
        val start = if (second == null) 52 else tripleStart
        val stride = 4 * (width + 1)
        var low = 0
        var high = if (second == null) bigrams else trigrams
        while (low < high) {
            val mid = (low + high) ushr 1
            val at = start + mid * stride
            var cmp = data.getInt(at).compareTo(first)
            if (cmp == 0 && second != null) cmp = data.getInt(at + 4).compareTo(second)
            if (cmp == 0) cmp = data.getInt(at + 4 * (width - 1)).compareTo(word)
            if (cmp == 0) return data.getInt(at + 4 * width)
            if (cmp < 0) low = mid + 1 else high = mid
        }
        return 0
    }

    fun following(first: Int, second: Int? = null, minimum: Int = 1): Map<Int, Int> {
        val result = linkedMapOf<Int, Int>()
        visitFollowing(first, second, minimum, { false }) { id, count -> result[id] = count }
        return result
    }

    fun visitFollowing(first: Int, second: Int?, minimum: Int, expired: () -> Boolean,
        visit: (Int, Int) -> Unit): Boolean {
        val triples = second != null
        val start = if (triples) tripleStart else 52
        val stride = if (triples) 16 else 12
        val count = if (triples) trigrams else bigrams
        fun compare(row: Int): Int {
            val at = start + row * stride
            val cmp = data.getInt(at).compareTo(first)
            return if (cmp != 0 || second == null) cmp else data.getInt(at + 4).compareTo(second)
        }
        var low = lowerBound(count, ::compare)
        while (low < count && compare(low) == 0) {
            if (low and 15 == 0 && expired()) return false
            val at = start + low * stride + if (triples) 8 else 4
            val observations = data.getInt(at + 4)
            if (observations >= minimum) visit(data.getInt(at), observations)
            low++
        }
        return !expired()
    }

    /** A retained trigram can support a pair omitted from the smaller bigram table. */
    fun trigramPrefixes(first: Int, minimum: Int, expired: () -> Boolean): Map<Int, Int> {
        var row = lowerBound(trigrams) { data.getInt(tripleStart + 16 * it).compareTo(first) }
        val result = linkedMapOf<Int, Int>()
        while (row < trigrams) {
            val start = tripleStart + 16 * row
            if (data.getInt(start) != first) break
            val second = data.getInt(start + 4)
            var observations = 0L
            while (row < trigrams) {
                val at = tripleStart + 16 * row
                if (data.getInt(at) != first || data.getInt(at + 4) != second) break
                if (expired()) return emptyMap()
                observations += data.getInt(at + 12)
                row++
            }
            if (observations >= minimum) result[second] = observations.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        return result
    }

    private inline fun lowerBound(size: Int, compare: (Int) -> Int): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (compare(mid) < 0) low = mid + 1 else high = mid
        }
        return low
    }

    fun complete(history: List<String>, prefix: String, limit: Int = 3): List<String> {
        if (limit <= 0) return emptyList()
        val normalized = TypedLexicon.key(prefix)
        return rankedContinuations(history)
            .filter { TypedLexicon.key(it).startsWith(normalized) }.take(limit).toList()
    }

    private data class ContinuationRanking(
        val last: Int,
        val before: Int?,
        val conversation: RussianWordContext?,
        val orderedIds: IntArray,
    )

    @Volatile private var lastRanking: ContinuationRanking? = null

    fun rankedContinuations(history: List<String>, conversation: RussianWordContext? = null): Sequence<String> {
        val word = history.lastOrNull() ?: return emptySequence()
        val last = dictionary.contextId(word) ?: return emptySequence()
        val before = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        // Every letter in the current word shares this ranking of the preceding context.
        val cached = lastRanking
        if (cached != null && cached.last == last && cached.before == before && cached.conversation === conversation)
            return cached.orderedIds.asSequence().map(dictionary::word)
        val scores = scores(last, before).probabilities
        val conversational = conversation?.scores(last, before)
        if (conversational != null && conversational.observations > 0) {
            // Sparse openings contribute without overruling better-supported general context.
            val support = conversational.observations.toDouble()
            val weight = 0.75 * support / (support + 8)
            scores.replaceAll { _, score -> (1 - weight) * score }
            conversational.probabilities.forEach { (id, score) -> scores[id] = (scores[id] ?: 0.0) + weight * score }
        }
        val ordered = scores.entries.sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.value }.thenBy { it.key })
        val ids = IntArray(ordered.size) { ordered[it].key }
        lastRanking = ContinuationRanking(last, before, conversation, ids)
        return ids.asSequence().map(dictionary::word)
    }

    private data class Distribution(val probabilities: MutableMap<Int, Double>, val observations: Long)

    private fun scores(last: Int, before: Int?): Distribution {
        val pairs = following(last)
        val triples = before?.let { following(it, last) }.orEmpty()
        val scores = mutableMapOf<Int, Double>()
        val pairCount = pairs.values.sumOf(Int::toLong)
        val tripleCount = triples.values.sumOf(Int::toLong)
        val pairTotal = pairCount.toDouble().coerceAtLeast(1.0)
        val tripleTotal = tripleCount.toDouble().coerceAtLeast(1.0)
        pairs.forEach { (id, count) -> scores[id] = count / pairTotal * if (triples.isEmpty()) 1.0 else 0.2 }
        triples.forEach { (id, count) -> scores[id] = scores.getOrDefault(id, 0.0) + 0.8 * count / tripleTotal }
        return Distribution(scores, if (tripleCount > 0) tripleCount else pairCount)
    }
}
