// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import ru.govorun.keyboard.suggestions.KeyboardLearning
import ru.govorun.keyboard.suggestions.TypedDictionary
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.suggestions.TypingCompletionData
import ru.govorun.swipecore.EnglishSwipeEngine
import ru.govorun.swipecore.FutoSwipeEngine
import ru.govorun.swipecore.GestureInput
import ru.govorun.swipecore.RuntimeAssets
import ru.govorun.swipecore.SwipeEncoder
import ru.govorun.swipecore.WordIndex

data class TracePoint(val x: Double, val y: Double, val time: Double)

/** Owned by the keyboard's decode worker; destroyed after its last queued gesture. */
internal class KeyboardSwipeSession(private val context: Context) {
    private var encoder: SwipeEncoder? = null
    private val engines = mutableMapOf<String, KeyboardSwipeEngine>()

    fun engine(language: String) = engines.getOrPut(language) {
        val shared = encoder ?: SwipeEncoder().also { encoder = it }
        KeyboardSwipeEngine(context, language, shared)
    }

    fun prepare(language: String) {
        if (isPrepared(language)) return
        engine(language).warmup()
        if (language == "ru") {
            TypingCompletionData.get(context.assets, language)
            PersonalDictionary.profile(context).properNames.prepare()
        }
    }

    fun isPrepared(language: String) = language in engines

    fun release() {
        try {
            for (engine in engines.values) withSwipeDecoder { engine.close() }
        } finally {
            engines.clear()
            val loaded = encoder
            encoder = null
            loaded?.let { withSwipeDecoder { it.close() } }
        }
    }
}

/** Both languages use the measured key bounds and the shared native dictionary search. */
class KeyboardSwipeEngine @JvmOverloads constructor(
    private val context: Context,
    private val language: String,
    sharedEncoder: SwipeEncoder? = null,
) : AutoCloseable {
    private val alphabet = when (language) {
        "ru" -> GestureInput.ALPHABET
        "en" -> GestureInput.ENGLISH_ALPHABET
        else -> throw IllegalArgumentException("Unsupported swipe language")
    }
    private val personal = PersonalDictionary.profile(context).vocabulary(language)
    private val memory = personal.words
    private val vocabulary by lazy { TypingCompletionData.get(context.assets, language) }
    private val hyphens = if (language == "ru") TypingCompletionData.hyphens(context.assets) else null
    private val russian = if (language == "ru") FutoSwipeEngine(RuntimeAssets.install(context), memory, true, sharedEncoder) else null
    private val english = if (language == "en") EnglishSwipeEngine(RuntimeAssets.installEnglish(context), memory, sharedEncoder) else null
    private val lookupDictionary by lazy { TypedDictionary(context, language, vocabulary, null, null, hyphens) }

    internal fun warmup() {
        russian?.warmup()
        english?.warmup()
    }

    internal fun lookupCompletions(word: String, personalize: Boolean, permitted: (String) -> Boolean) =
        lookupDictionary.lookupCompletions(word, personalize, permitted)

    val wordCount get() = russian?.wordCount() ?: english!!.wordCount()
    data class Result(val words: List<String>,val baseline: String?,val alternateSpelling: String?=null)
    fun decode(points: List<TracePoint>, bounds: Map<Char,FloatArray>, personalize: Boolean=true): List<String> {
        return decodeResult(points,bounds,personalize).words
    }
    fun decodeResult(points: List<TracePoint>,bounds: Map<Char,FloatArray>,personalize: Boolean=true,history: List<String> = emptyList()): Result {
        return decodeResult(points, bounds, personalize, history, emptyList())
    }

    internal fun decodeResult(points: List<TracePoint>, bounds: Map<Char, FloatArray>, personalize: Boolean,
        history: List<String>, explicitWords: List<String>): Result {
        val boxes = alphabet.flatMap { ch ->
            val b = bounds[ch] ?: throw IllegalArgumentException("Missing letter bounds")
            require(b.size==4); b.map(Float::toDouble)
        }.toDoubleArray()
        val x = DoubleArray(points.size) { points[it].x }
        val y = DoubleArray(points.size) { points[it].y }
        val time = DoubleArray(points.size) { points[it].time }
        english?.let {
            val result = it.decodeResult(x, y, time, boxes, personalize, explicitWords)
            val visible = result.words.filterNot { KeyboardLearning.ignored(context, it) }
            val words = if (personalize) keepSwipeEnding(visible, result.baseline, points, bounds) { prefix ->
                memory.available() && memory.entries().any { it.key == prefix }
            } else visible
            return Result(words, result.baseline)
        }
        val compounds = hyphens?.swipeCandidates(swipeEndpointKeys(points.firstOrNull(), bounds),
            swipeEndpointKeys(points.lastOrNull(), bounds)).orEmpty()
        val result = russian!!.decodeWithContext(x, y, time, boxes, personalize, history, compounds, explicitWords)
        val explicitKeys = explicitWords.mapTo(HashSet(), WordIndex::fold)
        fun spelling(word: String) = if (word in explicitWords) word else hyphens?.correction(word) ?: word
        val learned = if (personalize && memory.available()) personal.learnedKeys() else emptySet()
        fun eligible(word: String) = !KeyboardLearning.ignored(context, word) &&
            (TypedLexicon.key(word) in learned || WordIndex.fold(word) in explicitKeys || vocabulary?.predictions?.allows(word) != false)
        val visible = result.candidates.asSequence().map { spelling(it.word) }.filterIndexed { index, word ->
            eligible(word) && (index == 0 || word in compounds ||
                vocabulary?.id(word) != null || TypedLexicon.key(word) in learned || WordIndex.fold(word) in explicitKeys)
        }.distinct().take(3).toList()
        val baseline = result.baselineWord?.let(::spelling)?.takeIf(::eligible)
        val words = if (learned.isEmpty()) visible else
            keepSwipeEnding(visible, baseline, points, bounds) { it in learned }
        val alternate = result.candidates.firstOrNull { it.word == words.firstOrNull() }?.let(russian::alternateSpelling)
        return Result(words, baseline, alternate?.takeIf(::eligible))
    }

    private fun keepSwipeEnding(words: List<String>, baseline: String?, points: List<TracePoint>,
        bounds: Map<Char, FloatArray>, learned: (String) -> Boolean): List<String> {
        val first = words.firstOrNull() ?: return words
        val prefix = TypedLexicon.key(first)
        val complete = baseline?.takeIf {
            val base = TypedLexicon.key(it)
            learned(prefix) && !KeyboardLearning.ignored(context, it) &&
                (swipeConfirmsExtension(prefix, base, points, bounds) || swipePrefersEndpoints(prefix, base, points, bounds))
        } ?: return words
        return (listOf(complete) + words.filterNot { it.equals(complete, ignoreCase = true) }).take(3)
    }

    override fun close() { russian?.close(); english?.close() }
}

/** A Java/JNI loading failure must not terminate the keyboard or its practice screen. */
internal inline fun <T> withSwipeDecoder(action: () -> T): T? = try {
    action()
} catch (error: Exception) {
    android.util.Log.w("GovorunSwipe", "Swipe operation failed (${error.javaClass.simpleName})")
    null
} catch (error: LinkageError) {
    android.util.Log.w("GovorunSwipe", "Swipe runtime unavailable (${error.javaClass.simpleName})")
    null
}

internal fun swipeEndpointKeys(point: TracePoint?, bounds: Map<Char, FloatArray>): Set<Char> =
    if (point == null) emptySet() else bounds.filterValues { insideSwipeKey(point, it, inset = -.15) }.keys

/** Resolve a deliberate shortcut path only when its endpoints and at least one turn hit key centers. */
internal fun swipeAnchorWord(points: List<TracePoint>, bounds: Map<Char, FloatArray>): String? {
    if (points.size < 3) return null
    val size = bounds.values.firstOrNull() ?: return null
    val width = (size[2] - size[0]).toDouble()
    val height = (size[3] - size[1]).toDouble()
    if (width <= 0 || height <= 0) return null
    val anchors = mutableListOf(points.first())

    fun collect(start: Int, end: Int): Boolean {
        if (anchors.size == 32) return false
        val from = points[start]
        val to = points[end]
        val dx = (to.x - from.x) / width
        val dy = (to.y - from.y) / height
        val length = dx * dx + dy * dy
        var farthest = -1
        var deviation = .35 * .35
        for (index in start + 1 until end) {
            val px = (points[index].x - from.x) / width
            val py = (points[index].y - from.y) / height
            val position = if (length == 0.0) 0.0 else ((px * dx + py * dy) / length).coerceIn(0.0, 1.0)
            val x = px - position * dx
            val y = py - position * dy
            val distance = x * x + y * y
            if (distance > deviation) {
                farthest = index
                deviation = distance
            }
        }
        if (farthest >= 0) return collect(start, farthest) && collect(farthest, end)
        anchors.add(to)
        return true
    }

    if (!collect(0, points.lastIndex) || anchors.size < 3) return null
    val word = StringBuilder()
    for (point in anchors) {
        val key = bounds.entries.singleOrNull { insideSwipeKey(point, it.value, inset = .25) }?.key ?: return null
        if (word.lastOrNull() != key) word.append(key)
    }
    return word.toString().takeIf { it.length >= 3 }
}

/** A learned prefix can stay selectable when the base decoder and the gesture agree on another key. */
internal fun swipeConfirmsExtension(prefix: String, complete: String, points: List<TracePoint>,
    bounds: Map<Char, FloatArray>): Boolean {
    if (prefix.isEmpty() || complete.length <= prefix.length || !complete.startsWith(prefix) ||
        prefix.last() == complete.last()) return false
    val end = points.lastOrNull() ?: return false
    val finalKey = bounds[complete.last()] ?: return false
    if (!insideSwipeKey(end, finalKey)) return false
    val prefixKey = bounds[prefix.last()] ?: return false
    return points.any { insideSwipeKey(it, prefixKey) }
}

/** A contact well inside the base word's starting or ending key rules out a different learned endpoint. */
internal fun swipePrefersEndpoints(personal: String, base: String, points: List<TracePoint>,
    bounds: Map<Char, FloatArray>): Boolean {
    if (personal.isEmpty() || base.isEmpty() || points.size < 2) return false
    fun confirms(point: TracePoint, expected: Char, proposed: Char): Boolean {
        if (expected == proposed) return false
        val key = bounds[expected] ?: return false
        val alternative = bounds[proposed] ?: return false
        return insideSwipeKey(point, key) && !insideSwipeKey(point, alternative, inset = -.15)
    }
    return confirms(points.first(), base.first(), personal.first()) ||
        confirms(points.last(), base.last(), personal.last())
}

private fun insideSwipeKey(point: TracePoint, bounds: FloatArray, inset: Double = .15): Boolean {
    val xInset = (bounds[2] - bounds[0]) * inset
    val yInset = (bounds[3] - bounds[1]) * inset
    return point.x >= bounds[0] + xInset && point.x <= bounds[2] - xInset &&
        point.y >= bounds[1] + yInset && point.y <= bounds[3] - yInset
}
