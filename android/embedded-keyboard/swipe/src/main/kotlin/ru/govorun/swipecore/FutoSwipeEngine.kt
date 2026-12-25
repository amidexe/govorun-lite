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
        @JvmField val contextBoosts: Map<String, Double>,
        // Scratch space for the final alignment, owned by this decode only.
        internal val frames: FloatArray,
        internal val beam: DoubleArray,
        internal val row: Int,
        internal val forecast: FloatArray?,
    ) {
        internal var reviewed: SwipeRouteChoice.Reviewed? = null
        // A timeout also consumes the single language worker slot for this gesture.
        internal var requestedContext = false
        val canScoreContinuations get() = !requestedContext && reviewed == null && row >= 0
    }

    /** Reuse candidates scored when choosing this result. Never run the model again. */
    fun thirdAlternative(result: Result, visible: List<String>, allowed: (Int, String) -> Boolean): String? =
        result.reviewed?.third(visible, words::word, allowed)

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

    /** Apply the same dictionary-ID exclusions to spellings recovered outside the beam. */
    fun dictionaryId(word: String) = words.find(word)

    /** The normal path already uses at most one batch of full spelling scores.
     * Only offer unused capacity to a low-evidence winner. The caller supplies
     * nearby initial keys, in order of distance from the observed touch. */
    fun unreviewedContinuations(result: Result, starts: List<Char>, visit: (Int, String) -> Unit): Boolean {
        val index = context ?: return false
        if (!result.canScoreContinuations || starts.isEmpty()) return false
        var remaining = 2048
        for (start in starts) {
            val span = words.prefixRange(start.toString())
            remaining -= index.visit(result.row, span[0], span[1], remaining) { id ->
                visit(id, words.word(id))
            }
            if (remaining <= 0) break
        }
        return true
    }

    fun warmup() {
        val letters = GestureInput.ALPHABET.length
        decoder.run(encoder.emissions(GestureInput.warmup(letters), letters), SCORING, PRUNING)
    }

    /** A possible long spelling for a close result. Coordinates are expressed
     * in actual horizontal and vertical key pitches, independent of resolution. */
    fun longAlternative(result: Result, x: DoubleArray, y: DoubleArray, time: DoubleArray,
        boxes: DoubleArray, history: List<String>,
        scoreWords: ((List<String>) -> DoubleArray?)? = null): Pair<Int, String>? {
        result.reviewed = null
        val first = result.candidates.firstOrNull() ?: return null
        val second = result.candidates.getOrNull(1) ?: return null
        val boost = result.contextBoosts[first.word] ?: 0.0
        if (first.id < 0 || first.word.length !in 3..24 ||
            x.size !in 3..MAX_ALIGNMENT_POINTS || y.size != x.size || time.size != x.size) return null
        val usual = first.word.length >= 4 && boost < .5
        val recoverTurn = usual && first.word.length >= 5 && first.score - second.score < 2.8
        // A changed winner may be personal, a boundary repair, or a contextual
        // correction. Never use raw beam scores to undo such a choice.
        val beam = result.beam
        val contextual = history.isNotEmpty() && neuralContext != null
        val align = usual && first.word.length <= 20 && beam.size >= 4 && first.id == beam[0].toInt() &&
            (contextual || result.row >= 0 || first.word.length >= 5 && beam[1] - beam[3] < 3.0) &&
            (context?.boost(result.row, first.id) ?: 0.0) == 0.0
        // One unrelated learned entry triggers exact CTC rescoring for the entire beam.
        // A score difference alone gives no information about the origin of the leader.
        val reviewCandidates = neuralContext != null && !first.personal &&
            (history.isEmpty() || scoreWords != null) &&
            first.word.length <= 16 && beam.size >= 4 &&
            (0 until minOf(beam.size, 32) step 2).any { beam[it].toInt() == first.id }
        if (!recoverTurn && !align && !reviewCandidates) return null
        val alphabet = GestureInput.ALPHABET
        if (boxes.size != 4 * alphabet.length) return null
        val raw = first.score - SCORING[1] * first.word.length - boost
        fun center(i: Int, axis: Int) = (boxes[4 * i + axis] + boxes[4 * i + axis + 2]) * .5
        val left = center(alphabet.indexOf('й'), 0)
        val top = center(alphabet.indexOf('й'), 1)
        val dx = (center(alphabet.indexOf('х'), 0) - left) / 10
        val dy = center(alphabet.indexOf('ф'), 1) - top
        if (dx <= 0.0 || dy <= 0.0) return null
        val keys = FloatArray(2 * alphabet.length)
        for (i in alphabet.indices) {
            keys[2 * i] = ((center(i, 0) - left) / dx).toFloat()
            keys[2 * i + 1] = ((center(i, 1) - top) / dy).toFloat()
        }
        // A retransmitted (x, y, time) sample carries zero additional motion.
        // Keep stationary samples at different times and every distinct move,
        // even at the same millisecond. Never mutate the recorded trace.
        val used = distinctMotion(x, y, time)
        val count = used?.size ?: x.size
        if (count < 3) return null
        val trace = FloatArray(3 * count)
        for (i in 0 until count) {
            val j = used?.get(i) ?: i
            trace[3 * i] = ((x[j] - left) / dx).toFloat()
            trace[3 * i + 1] = ((y[j] - top) / dy).toFloat()
            trace[3 * i + 2] = (time[j] - time[0]).toFloat()
        }
        fun labels(surface: String): IntArray {
            val key = WordIndex.fold(surface)
            return IntArray(key.length) { alphabet.indexOf(key[it]) }
        }
        fun turn(): Int? {
            if (!recoverTurn) return null
            val original = labels(first.word)
            val id = decoder.route(first.id, original, raw, keys, trace)
            if (id >= 0) return id
            if (id != SHARPEN || first.score - second.score >= 1.0) return null
            // The optional second encoder pass uses a quadratic smoothing
            // window in the worst case. Geometry still runs on the entire path.
            if (count > MAX_SHARPEN_POINTS) return null
            fun samples(source: DoubleArray) =
                if (used == null) source else DoubleArray(count) { source[used[it]] }
            val clock = samples(time)
            val (xx, yy) = SwipeTurns.sharpen(samples(x), samples(y), clock, dx, dy)
            val retry = decodeWithContext(xx, yy, clock, boxes, false, history)
            val other = retry.candidates.firstOrNull() ?: return null
            if (other.id < 0 || other.id == first.id || other.word.length !in 8..24 ||
                other.score - (retry.candidates.getOrNull(1)?.score ?: return null) <= .7) return null
            val strength = other.score - SCORING[1] * other.word.length - (retry.contextBoosts[other.word] ?: 0.0)
            return decoder.route(first.id, original, raw, keys, trace, labels(other.word), strength)
                .takeIf { it == other.id }
        }
        val originalTurn = turn()
        if (originalTurn != null) return originalTurn to words.word(originalTurn)
        val pairs = if (align) context?.continuations(result.row) else null
        var id = if (align && (contextual || pairs != null || first.word.length >= 5 && beam[1] - beam[3] < 3.0)) {
            val review = if (contextual) DoubleArray(NeuralContext.REVIEW_SIZE).also { it[0] = -1.0 } else null
            val choice = decoder.align(keys, trace, result.frames, beam, pairs, review)
            if (choice >= 0 || review == null || review[0] != first.id.toDouble()) choice
            else checkNotNull(neuralContext).review(review, history, result.forecast, words, context, result.row, beam)
        } else -1
        if (reviewCandidates) {
            val anchor = if (id >= 0) id else first.id
            val ranker = checkNotNull(neuralContext)
            val forecast = result.forecast ?: if (history.isEmpty()) null else ranker.predict(history)
            val pool = ranker.collect(decoder, anchor, keys, trace, result.frames, beam, forecast)
            val chosen = ranker.rescueChoice(pool, history, forecast, keys, trace,
                words, context, result.row, scoreWords, { result.requestedContext = true }) { result.reviewed = it }
            if (chosen >= 0 && result.candidates.none { it.personal && it.id == chosen }) {
                id = if (chosen == first.id) -1 else chosen
            }
        }
        return if (id in 0 until words.size()) id to words.word(id) else null
    }

    /** Null is the common case and needs no index array. */
    private fun distinctMotion(x: DoubleArray, y: DoubleArray, time: DoubleArray): IntArray? {
        var kept: IntArray? = null
        var n = 1
        for (i in 1 until x.size) {
            if (time[i] == time[i - 1] && x[i] == x[i - 1] && y[i] == y[i - 1]) {
                if (kept == null) kept = IntArray(x.size) { it }
            } else {
                if (kept != null) kept[n] = i
                n++
            }
        }
        return kept?.copyOf(n)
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
        val row = context?.row(history.lastOrNull()) ?: -1
        val forecast = if (history.size > 1 && base.isNotEmpty()) neuralContext?.predict(history) else null
        val boosts = contextBoosts(history, base, row, forecast)
        val rankedWords = personalRanker.rank(emissions, base, personalize, boosts, explicitWords)
        val (regular, supplemental) = if (supplementalCompounds.isEmpty()) {
            scoreCompounds(emissions, compounds) to emptyList()
        } else {
            scoreCompounds(emissions, supplementalCompounds + compounds).partition { it.word in compounds }
        }
        val candidates = if (compounds.isEmpty()) rankedWords else (rankedWords + regular).sortedByDescending { it.score }
        return Result(candidates, base.firstOrNull()?.word, supplemental, boosts, emissions, ranked, row, forecast)
    }

    private fun contextBoosts(history: List<String>, base: List<SwipeCandidate>, row: Int, forecast: FloatArray?): Map<String, Double> {
        val limit = minOf(10, base.size)
        val residual = if (forecast != null) neuralContext?.boosts(history, base, limit, forecast) else null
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
        const val SHARPEN = -2
        private const val MAX_SHARPEN_POINTS = 480
        // Frozen coefficients selected on the permitted HeliBoard validation set.
        // Preserve high-rate motion through geometric alignment. Same bound as
        // routes::MAX_INPUT, including the final release.
        private const val MAX_ALIGNMENT_POINTS = 8193
        val SCORING = doubleArrayOf(0.1, 2.1745, 0.5)
        val PRUNING = doubleArrayOf(0.1902, 1.0382)
    }
}
