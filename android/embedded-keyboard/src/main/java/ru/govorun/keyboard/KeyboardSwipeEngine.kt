// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import ru.govorun.keyboard.suggestions.KeyboardLearning
import ru.govorun.keyboard.suggestions.TypedDictionary
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.suggestions.TypingCompletionData
import ru.govorun.keyboard.suggestions.withYoAlternative
import ru.govorun.keyboard.suggestions.yoAlternative
import ru.govorun.swipecore.EnglishSwipeEngine
import ru.govorun.swipecore.FutoSwipeEngine
import ru.govorun.swipecore.GestureInput
import ru.govorun.swipecore.RuntimeAssets
import ru.govorun.swipecore.SwipeCandidate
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
        val measure = android.util.Log.isLoggable("GovorunSwipeTiming", android.util.Log.DEBUG)
        val start = if (measure) android.os.SystemClock.uptimeMillis() else 0
        val engine = engine(language)
        val initialized = if (measure) android.os.SystemClock.uptimeMillis() else 0
        engine.warmup()
        val warmed = if (measure) android.os.SystemClock.uptimeMillis() else 0
        if (language == "ru") {
            TypingCompletionData.get(context.assets, language)
            val typed = if (measure) android.os.SystemClock.uptimeMillis() else 0
            PersonalDictionary.profile(context).properNames.prepare()
            if (measure) android.util.Log.d("GovorunSwipeTiming",
                "prepare start=$start init=${initialized - start} warm=${warmed - initialized} " +
                    "typed=${typed - warmed} names=${android.os.SystemClock.uptimeMillis() - typed}")
        }
    }

    fun isPrepared(language: String) = language in engines

    fun partialSpelling(language: String, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
        shown: String): String? {
        val model = encoder ?: return null
        val russian = language == "ru"
        val alphabet = if (russian) GestureInput.ALPHABET else GestureInput.ENGLISH_ALPHABET
        val boxes = DoubleArray(alphabet.length * 4)
        for ((i, letter) in alphabet.withIndex()) {
            val rect = bounds[letter] ?: return null
            for (j in 0..3) boxes[i * 4 + j] = rect[j].toDouble()
        }
        val x = DoubleArray(points.size) { points[it].x }
        val y = DoubleArray(points.size) { points[it].y }
        val time = DoubleArray(points.size) { points[it].time }
        val input = if (russian) GestureInput.prepare(x, y, time, boxes)
            else GestureInput.prepareEnglish(x, y, time, boxes)
        val engine = engines[language] ?: return null
        // While moving, prefer an extension. Never replace a label just to show
        // another guess of the same length. At rest the full decoder takes over.
        return model.partialSpelling(input, alphabet) {
            it.length > shown.length && (shown.isEmpty() || it.startsWith(shown.dropLast(1))) &&
                engine.hasPrefix(it)
        }
    }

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
    private val measureStartup = android.util.Log.isLoggable("GovorunSwipeTiming", android.util.Log.DEBUG)
    private var startupStage = if (measureStartup) android.os.SystemClock.uptimeMillis() else 0
    private fun markStartup(stage: String) {
        if (measureStartup) {
            val now = android.os.SystemClock.uptimeMillis()
            android.util.Log.d("GovorunSwipeTiming", "engine lang=$language stage=$stage elapsed=${now - startupStage}")
            startupStage = now
        }
    }

    private val personal = PersonalDictionary.profile(context).vocabulary(language).also { markStartup("personal") }
    private val memory = personal.words
    private val vocabulary by lazy { TypingCompletionData.get(context.assets, language) }
    private val yoSpellings by lazy { TypingCompletionData.yoSpellings(context.assets) }
    private val hyphens by lazy {
        if (language == "ru") TypingCompletionData.hyphens(context.assets) else null
    }
    private val russian = if (language == "ru") {
        val directory = RuntimeAssets.install(context).also { markStartup("assets") }
        FutoSwipeEngine(directory, memory, true, sharedEncoder) { dictionaryWord, learnedWord ->
            yoSpellings?.keepsDictionarySpelling(dictionaryWord, learnedWord) == true &&
                !KeyboardLearning.ignored(context, dictionaryWord)
        }.also { markStartup("native") }
    } else null
    private val english = if (language == "en") EnglishSwipeEngine(RuntimeAssets.installEnglish(context), memory, sharedEncoder) else null
    private val lookupDictionary by lazy { TypedDictionary(context, language, vocabulary, null, null, hyphens) }
    private val englishRepeatWords by lazy(LazyThreadSafetyMode.NONE) {
        try {
            context.assets.open("keyboard/english-swipe-repeat-words.txt").bufferedReader().useLines { it.toSet() }
        } catch (_: java.io.IOException) {
            emptySet()
        }
    }

    internal fun warmup() {
        russian?.warmup()
        english?.warmup()
        // TypingDictionaries prepares the same index while the native decoder is opened.
        hyphens
    }

    internal fun lookupCompletions(word: String, personalize: Boolean, permitted: (String) -> Boolean) =
        lookupDictionary.lookupCompletions(word, personalize, permitted)

    internal fun hasPrefix(value: String) = vocabulary?.prefixIds(value)?.isEmpty() != true

    val wordCount get() = russian?.wordCount() ?: english!!.wordCount()
    data class Result(val words: List<String>,val baseline: String?,val alternateSpelling: String?=null)
    fun decode(points: List<TracePoint>, bounds: Map<Char,FloatArray>, personalize: Boolean=true): List<String> {
        return decodeResult(points,bounds,personalize).words
    }
    fun decodeResult(points: List<TracePoint>,bounds: Map<Char,FloatArray>,personalize: Boolean=true,history: List<String> = emptyList()): Result {
        return decodeResult(points, bounds, personalize, history, emptyList())
    }

    internal fun decodeResult(points: List<TracePoint>, bounds: Map<Char, FloatArray>, personalize: Boolean,
        history: List<String>, explicitWords: List<String>, restoreYo: Boolean = true, restoreBoundaries: Boolean = true,
        permitted: (String) -> Boolean = { true }): Result {
        val boxes = alphabet.flatMap { ch ->
            val b = bounds[ch] ?: throw IllegalArgumentException("Missing letter bounds")
            require(b.size==4); b.map(Float::toDouble)
        }.toDoubleArray()
        val x = DoubleArray(points.size) { points[it].x }
        val y = DoubleArray(points.size) { points[it].y }
        val time = DoubleArray(points.size) { points[it].time }
        val repeated by lazy(LazyThreadSafetyMode.NONE) { swipeRepeatedSpelling(points, bounds) }
        fun learnedRepeat(): String? {
            if (!personalize || !memory.hasEntries()) return null
            val spelling = repeated ?: return null
            val key = WordIndex.fold(spelling)
            return memory.entries().firstOrNull { it.key == key }?.word
        }
        fun preferRepeat(words: List<String>, spelling: String?): List<String> {
            if (spelling == null || !permitted(spelling) || KeyboardLearning.ignored(context, spelling)) return words
            val first = words.firstOrNull()
            if (spelling.equals(first, ignoreCase = true) || explicitWords.any { it.equals(first, ignoreCase = true) }) return words
            return (listOf(spelling) + words.filterNot { it.equals(spelling, ignoreCase = true) }).take(3)
        }
        english?.let { engine ->
            val result = engine.decodeResult(x, y, time, boxes, personalize, explicitWords)
            val visible = result.words.filterNot { KeyboardLearning.ignored(context, it) }
            val words = if (personalize) keepSwipeEnding(visible, result.baseline, points, bounds) { prefix ->
                memory.available() && memory.entries().any { it.key == prefix }
            } else visible
            val repeat = learnedRepeat() ?: repeated?.let { spelling ->
                engine.exactSpelling(spelling) ?: spelling.takeIf(englishRepeatWords::contains) ?: vocabulary?.displayCase(spelling)
            }
            return Result(preferRepeat(words, repeat), result.baseline)
        }
        val starts = swipeEndpointKeys(points.firstOrNull(), bounds)
        val ends = swipeEndpointKeys(points.lastOrNull(), bounds)
        val compounds = hyphens?.swipeCandidates(starts, ends).orEmpty()
        val supplemental = hyphens?.attestedSwipeCandidates(starts, ends).orEmpty()
            .filterKeys { it !in compounds && vocabulary?.predictions?.allows(it) != false }
        val result = russian!!.decodeWithContext(x, y, time, boxes, personalize, history, compounds, explicitWords, supplemental)
        val explicitKeys = explicitWords.mapTo(HashSet(), WordIndex::fold)
        val learned = if (personalize && memory.available()) personal.learnedKeys() else emptySet()
        fun userWord(word: String) = WordIndex.fold(word) in explicitKeys || TypedLexicon.key(word) in learned
        fun spelling(word: String) = if (userWord(word)) word else hyphens?.correction(word) ?: word
        fun eligible(word: String) = word.none(Char::isWhitespace) && !KeyboardLearning.ignored(context, word) &&
            (TypedLexicon.key(word) in learned || WordIndex.fold(word) in explicitKeys || vocabulary?.predictions?.allows(word) != false)
        fun known(word: String) = vocabulary?.id(word) != null ||
            TypedLexicon.key(word) in learned || WordIndex.fold(word) in explicitKeys
        fun visibleWords(candidates: List<SwipeCandidate>, compoundWords: Set<String>) = candidates.asSequence()
            .map { spelling(it.word) }.filterIndexed { index, word ->
                eligible(word) && (index == 0 || word in compoundWords || known(word))
            }.distinct().take(3).toList()
        val visible = visibleWords(result.candidates, compounds.keys)
        val baseline = result.baselineWord?.let(::spelling)?.takeIf(::eligible)
        val original = if (learned.isEmpty()) visible else preferRepeat(
            keepSwipeEnding(visible, baseline, points, bounds) { it in learned }, learnedRepeat())
        val displayed = if (result.compoundAlternatives.isEmpty()) emptyList() else original.filter(permitted)
        val ordinary = original.firstOrNull()
        val boundaries by lazy(LazyThreadSafetyMode.NONE) { RussianSwipeBoundaries(bounds) }
        val boundary = if (restoreBoundaries && ordinary != null && (compounds.isNotEmpty() || supplemental.isNotEmpty()) && !userWord(ordinary)) {
            val alternatives = result.candidates.asSequence().map(SwipeCandidate::word)
                .filter { it != ordinary && '-' !in it && known(it) && eligible(it) }.take(8)
            boundaries.preferred(points, ordinary, alternatives, compounds + supplemental) { word ->
                eligible(word) && permitted(word)
            }
        } else null
        val words = if (boundary != null) {
            (listOf(boundary) + original.filterNot { it.equals(boundary, ignoreCase = true) }).take(3)
        } else if (displayed.isEmpty()) original else {
            val scored = (result.candidates + result.compoundAlternatives).sortedByDescending { it.score }
            val ranked = visibleWords(scored, compounds.keys + supplemental.keys).filter(permitted)
            val compound = ranked.firstOrNull { candidate ->
                candidate in supplemental && displayed.none { it.equals(candidate, ignoreCase = true) }
            }
            val first = displayed.first()
            when {
                compound == null -> original
                // Explicit and learned choices keep their priority over the shared vocabulary.
                ranked.firstOrNull() == compound && !userWord(first) && boundaries.favors(points, compound, first) ->
                    listOf(compound) + displayed.take(2)
                vocabulary != null && !known(first) && compound.replace("-", "").equals(first, ignoreCase = true) ->
                    listOf(compound) + displayed.drop(1)
                else -> displayed.take(2) + compound
            }
        }
        val firstChoice = words.firstOrNull() ?: return Result(words, baseline)
        // Preserve personal choices, compounds and filters. Only reorder an existing
        // decoder candidate when the winning word skips an unambiguous turn.
        val pathChoice = if (restoreBoundaries && !userWord(firstChoice) && '-' !in firstChoice) {
            val alternatives = result.candidates.asSequence().take(10).map { spelling(it.word) }
                .filter { it != firstChoice && '-' !in it && known(it) && eligible(it) && permitted(it) }
            swipePathChoice(firstChoice, alternatives, points, bounds)
        } else null
        val chosen = pathChoice ?: firstChoice
        val ordered = if (pathChoice == null) words else
            (listOf(chosen) + words.filterNot { it.equals(chosen, ignoreCase = true) }).take(3)
        val alternate = result.candidates.firstOrNull { it.word == chosen }?.let(russian::alternateSpelling)
        fun permittedSpelling(word: String) = eligible(word) && permitted(word)
        val restored = if (restoreYo && chosen !in explicitWords && TypedLexicon.key(chosen) !in learned) {
            yoSpellings?.restore(chosen)?.takeIf(::permittedSpelling)
        } else null
        val offered = if (restored == null) {
            ordered.withYoAlternative(vocabulary?.yoAlternative(chosen, allowPlain = true, allowed = ::permittedSpelling))
        } else {
            // An unambiguous restoration is the same word and needs only one slot.
            listOf(restored) + ordered.drop(1).filterNot { TypedLexicon.key(it) == TypedLexicon.key(restored) }
        }
        return Result(offered, baseline, alternate?.takeIf { eligible(it) && it !in offered })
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
internal fun swipeAnchorWord(
    points: List<TracePoint>, bounds: Map<Char, FloatArray>, tolerance: Double = .35,
    preserveReversals: Boolean = false,
): String? {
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
        var deviation = tolerance * tolerance
        var progress = 0.0
        for (index in start + 1 until end) {
            val px = (points[index].x - from.x) / width
            val py = (points[index].y - from.y) / height
            val position = if (length == 0.0) 0.0 else ((px * dx + py * dy) / length).coerceIn(progress, 1.0)
            // Distance to the segment alone hides a turn back along
            // the same row. Monotone progress keeps the return leg measurable.
            if (preserveReversals) progress = position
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

internal fun insideSwipeKey(point: TracePoint, bounds: FloatArray, inset: Double = .15): Boolean {
    val xInset = (bounds[2] - bounds[0]) * inset
    val yInset = (bounds[3] - bounds[1]) * inset
    return point.x >= bounds[0] + xInset && point.x <= bounds[2] - xInset &&
        point.y >= bounds[1] + yInset && point.y <= bounds[3] - yInset
}
