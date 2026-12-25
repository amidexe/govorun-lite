// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.File
import java.io.IOException

/** English dictionary and ranking for the shared swipe encoder. One worker owns each engine. */
class EnglishSwipeEngine @JvmOverloads @Throws(IOException::class) constructor(
    directory: File, private val personal: PersonalWords? = null,
    sharedEncoder: SwipeEncoder? = null,
) : AutoCloseable {
    private val encoder = sharedEncoder ?: SwipeEncoder()
    private val ownsEncoder = sharedEncoder == null
    class Result internal constructor(@JvmField val words: List<String>, @JvmField val baseline: String?)

    private val dictionary = File(directory, "swipe-en").takeIf { it.isDirectory } ?: directory
    private val words = WordIndex(File(dictionary, "words.dat"))
    private var closed = false
    private val beam: BeamDecoder
    private val personalRanker: PersonalRanker

    init {
        var decoder: BeamDecoder? = null
        try {
            decoder = BeamDecoder(File(dictionary, "beam.dat").absolutePath)
            encoder.open(directory)
            beam = decoder
            personalRanker = PersonalRanker(personal, words, beam, GestureInput.ENGLISH_ALPHABET, SCORING[0], SCORING[1], SCORING[2])
        } catch (error: Throwable) {
            if (ownsEncoder) encoder.close()
            decoder?.close()
            try { words.close() } catch (closeError: IOException) { error.addSuppressed(closeError) }
            throw error
        }
    }

    fun wordCount() = words.size()

    fun exactSpelling(word: String): String? {
        check(!closed) { "Swipe engine closed" }
        return words.find(word).takeIf { it >= 0 }?.let(words::word)
    }

    fun warmup() {
        val letters = GestureInput.ENGLISH_ALPHABET.length
        beam.run(encoder.emissions(GestureInput.warmup(letters), letters), SCORING, PRUNING)
    }

    fun decode(x: DoubleArray, y: DoubleArray, time: DoubleArray, bounds: DoubleArray): List<String> =
        decodeResult(x, y, time, bounds, true).words

    @JvmOverloads
    fun decodeResult(x: DoubleArray, y: DoubleArray, time: DoubleArray, bounds: DoubleArray, personalize: Boolean,
        explicitWords: List<String> = emptyList()): Result {
        check(!closed) { "Swipe engine closed" }
        val gesture = GestureInput.prepareEnglish(x, y, time, bounds)
        val emissions = encoder.emissions(gesture, GestureInput.ENGLISH_ALPHABET.length)
        val ranked = beam.run(emissions, SCORING, PRUNING)
        val useMemory = personalize && personal != null && personal.available() && personal.hasEntries()
        val count = if (useMemory) ranked.size else minOf(ranked.size, 6)
        val base = ArrayList<SwipeCandidate>(count / 2)
        for (i in 0 until count step 2) {
            val id = ranked[i].toInt()
            base.add(SwipeCandidate(id, words.word(id), ranked[i + 1]))
        }
        val candidates = if (useMemory || explicitWords.isNotEmpty())
            personalRanker.rank(emissions, base, personalize, explicitWords = explicitWords) else base
        return Result(List(minOf(3, candidates.size)) { candidates[it].word }, base.firstOrNull()?.word)
    }

    @JvmOverloads
    fun complete(prefix: String, personalize: Boolean = true): List<String> {
        check(!closed) { "Swipe engine closed" }
        if (prefix.length < 2) return emptyList()
        val result = ArrayList<String>(3)
        val seen = HashSet<String>()
        if (personalize && personal != null && personal.available()) {
            val key = WordIndex.fold(prefix)
            for (entry in personal.entries()) {
                if (entry.key.startsWith(key) && seen.add(entry.key)) result.add(entry.word)
                if (result.size == 3) return result
            }
        }
        val range = words.prefixRange(prefix)
        val bestIds = intArrayOf(-1, -1, -1)
        val best = doubleArrayOf(-1.0, -1.0, -1.0)
        for (start in range[0] until range[1] step 1024) {
            val ids = IntArray(minOf(1024, range[1] - start)) { start + it }
            val frequencies = beam.wordFrequencies(ids)
            for (i in ids.indices) {
                for (rank in best.indices) {
                    if (frequencies[i] <= best[rank]) continue
                    for (move in best.lastIndex downTo rank + 1) {
                        best[move] = best[move - 1]
                        bestIds[move] = bestIds[move - 1]
                    }
                    best[rank] = frequencies[i]
                    bestIds[rank] = ids[i]
                    break
                }
            }
        }
        for (id in bestIds) {
            if (id >= 0) {
                val word = words.word(id)
                if (seen.add(WordIndex.fold(word))) result.add(word)
            }
            if (result.size == 3) break
        }
        return result
    }

    @Throws(IOException::class)
    override fun close() {
        if (closed) return
        closed = true
        words.use {
            beam.use { if (ownsEncoder) encoder.close() }
        }
    }

    private companion object {
        val SCORING = doubleArrayOf(0.7, 0.15, 0.05)
        val PRUNING = doubleArrayOf(0.7, 0.0)
    }
}
