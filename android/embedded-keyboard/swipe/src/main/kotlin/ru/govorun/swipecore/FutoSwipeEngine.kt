// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale

/** One worker owns this engine and its optional correction memory. */
class FutoSwipeEngine @JvmOverloads @Throws(IOException::class) constructor(
    directory: File, private val personal: PersonalWords? = null, useContext: Boolean = false,
    sharedEncoder: SwipeEncoder? = null,
    keepDictionarySpelling: ((String, String) -> Boolean)? = null,
) : AutoCloseable {
    private val encoder = sharedEncoder ?: SwipeEncoder()
    private val ownsEncoder = sharedEncoder == null
    class Result internal constructor(
        @JvmField val candidates: List<SwipeCandidate>,
        @JvmField val baselineWord: String?,
        @JvmField val compoundAlternatives: List<SwipeCandidate>,
    )

    private val measureStartup = android.util.Log.isLoggable("GovorunSwipeTiming", android.util.Log.DEBUG)
    private var stageStart = if (measureStartup) android.os.SystemClock.uptimeMillis() else 0
    private fun markStartup(stage: String) {
        if (measureStartup) {
            val now = android.os.SystemClock.uptimeMillis()
            android.util.Log.d("GovorunSwipeTiming", "futo stage=$stage elapsed=${now - stageStart}")
            stageStart = now
        }
    }

    private val words = WordIndex(File(directory, "words.dat")).also { markStartup("words") }
    private val decoder: BeamDecoder
    private val context: ContextIndex?
    private val neuralContext: NeuralContext?
    private val spellings: SpellingIndex?
    private val personalRanker: PersonalRanker
    private var closed = false

    init {
        val beamFile = File(directory, "beam.dat")
        var beam: BeamDecoder? = null
        try {
            DataInputStream(beamFile.inputStream()).use { header ->
                header.skipBytes(16)
                if (Integer.reverseBytes(header.readInt()) != words.size()) throw IOException("Dictionary/word index count mismatch")
            }
            context = if (useContext) ContextIndex(File(directory, "context.dat"), File(directory, "words.dat"), words.size()) else null
            markStartup("context")
            val neuralFile = File(directory, "context-neural.dat")
            neuralContext = if (useContext && neuralFile.isFile) NeuralContext(Files.readAllBytes(neuralFile.toPath())) else null
            val spellingFile = File(directory, "spelling.dat")
            spellings = if (spellingFile.isFile) SpellingIndex(spellingFile, words.size()) else null
            markStartup("spelling")
            beam = BeamDecoder(beamFile.absolutePath)
            markStartup("beam")
            encoder.open(directory)
            markStartup("encoder")
            decoder = beam
            personalRanker = PersonalRanker(personal, words, beam, keepDictionarySpelling = keepDictionarySpelling)
        } catch (error: Throwable) {
            words.close()
            beam?.close()
            if (ownsEncoder) encoder.close()
            throw error
        }
    }

    fun wordCount() = words.size()

    fun warmup() {
        val letters = GestureInput.ALPHABET.length
        decoder.run(encoder.emissions(GestureInput.warmup(letters), letters), SCORING, PRUNING)
    }

    fun alternateSpelling(candidate: SwipeCandidate): String? {
        if (spellings == null || candidate.id < 0 || !words.word(candidate.id).equals(candidate.word, ignoreCase = true)) return null
        val alternate = spellings.find(candidate.id) ?: return null
        return alternate.takeIf { !it.equals(candidate.word, ignoreCase = true) && WordIndex.fold(it) == WordIndex.fold(candidate.word) }
    }

    @JvmOverloads
    fun decode(x: DoubleArray, y: DoubleArray, time: DoubleArray, boxes: DoubleArray, personalize: Boolean = true): List<SwipeCandidate> =
        decodeResult(x, y, time, boxes, personalize).candidates

    @JvmOverloads
    fun decodeResult(x: DoubleArray, y: DoubleArray, time: DoubleArray, boxes: DoubleArray, personalize: Boolean, previousWord: String? = null) =
        decodeWithContext(x, y, time, boxes, personalize, listOfNotNull(previousWord))

    @JvmOverloads
    fun decodeWithContext(
        x: DoubleArray, y: DoubleArray, time: DoubleArray, boxes: DoubleArray, personalize: Boolean,
        history: List<String>, compounds: Map<String, Int> = emptyMap(), explicitWords: List<String> = emptyList(),
        supplementalCompounds: Map<String, Int> = emptyMap(),
    ): Result {
        check(!closed) { "Swipe engine closed" }
        val prepared = GestureInput.prepare(x, y, time, boxes)
        val emissions = encoder.emissions(prepared, GestureInput.ALPHABET.length)
        val ranked = decoder.run(emissions, SCORING, PRUNING)
        val base = ArrayList<SwipeCandidate>(ranked.size / 2)
        for (i in ranked.indices step 2) {
            val id = ranked[i].toInt()
            base.add(SwipeCandidate(id, words.word(id), ranked[i + 1]))
        }
        val boosts = contextBoosts(history, base)
        val rankedWords = personalRanker.rank(emissions, base, personalize, boosts, explicitWords)
        val (regular, supplemental) = if (supplementalCompounds.isEmpty()) {
            scoreCompounds(emissions, compounds) to emptyList()
        } else {
            scoreCompounds(emissions, supplementalCompounds + compounds).partition { it.word in compounds }
        }
        val candidates = if (compounds.isEmpty()) rankedWords else (rankedWords + regular).sortedByDescending { it.score }
        return Result(candidates, base.firstOrNull()?.word, supplemental)
    }

    private fun contextBoosts(history: List<String>, base: List<SwipeCandidate>): Map<String, Double> {
        val row = context?.row(history.lastOrNull()) ?: -1
        val limit = minOf(10, base.size)
        val residual = if (history.size > 1 && limit > 0) neuralContext?.boosts(history, base, limit) else null
        if (row < 0 && residual == null) return emptyMap()
        val boosts = HashMap<String, Double>()
        for (i in 0 until limit) {
            val candidate = base[i]
            val boost = (if (row >= 0) context!!.boost(row, candidate.id) else 0.0) + (residual?.get(i) ?: 0.0)
            if (boost != 0.0) boosts[candidate.word] = boost
        }
        return boosts
    }

    private fun scoreCompounds(emissions: FloatArray, compounds: Map<String, Int>): List<SwipeCandidate> {
        if (compounds.isEmpty()) return emptyList()
        val surfaces = compounds.keys.toList()
        val offsets = IntArray(surfaces.size + 1)
        val paths = StringBuilder()
        for (i in surfaces.indices) {
            paths.append(WordIndex.fold(surfaces[i]).replace("-", ""))
            offsets[i + 1] = paths.length
        }
        val labels = IntArray(paths.length) { GestureInput.ALPHABET.indexOf(paths[it]) }
        val likelihoods = ExactCtc.scores(emissions, labels, offsets)
        val scored = ArrayList<SwipeCandidate>(surfaces.size)
        for (i in surfaces.indices) {
            if (!likelihoods[i].isFinite()) continue
            val length = offsets[i + 1] - offsets[i]
            val word = surfaces[i]
            val score = likelihoods[i] / Math.pow(length.toDouble(), SCORING[0]) + SCORING[1] * length +
                    SCORING[2] * Math.log1p(compounds.getValue(word).toDouble())
            scored.add(SwipeCandidate(-1, word, score))
        }
        return scored
    }

    @JvmOverloads
    fun complete(prefix: String, personalize: Boolean = true): List<String> {
        check(!closed) { "Swipe engine closed" }
        val result = LinkedHashSet<String>()
        if (prefix.length >= 2 && personalize && personal != null && personal.available()) {
            val key = WordIndex.fold(prefix)
            for (entry in personal.entries()) if (entry.key.startsWith(key)) result.add(entry.word)
        }
        result.addAll(words.complete(prefix, 3))
        return result.distinctBy { it.lowercase(Locale.ROOT) }.take(3)
    }

    @Throws(IOException::class)
    override fun close() {
        if (closed) return
        closed = true
        words.use {
            decoder.use { if (ownsEncoder) encoder.close() }
        }
    }

    private companion object {
        // Frozen coefficients selected on the permitted HeliBoard validation set.
        val SCORING = doubleArrayOf(0.1, 2.1745, 0.5)
        val PRUNING = doubleArrayOf(0.1902, 1.0382)
    }
}
