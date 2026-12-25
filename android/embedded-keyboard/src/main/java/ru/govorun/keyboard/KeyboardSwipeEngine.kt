// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import ru.govorun.keyboard.suggestions.KeyboardLearning
import ru.govorun.keyboard.suggestions.TypedDictionary
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.suggestions.TypingCompletionData
import ru.govorun.keyboard.suggestions.uniqueSavedNeighbor
import ru.govorun.keyboard.suggestions.withYoAlternative
import ru.govorun.keyboard.suggestions.yoAlternative
import ru.govorun.swipecore.EnglishSwipeEngine
import ru.govorun.swipecore.FutoSwipeEngine
import ru.govorun.swipecore.GestureInput
import ru.govorun.swipecore.RuntimeAssets
import ru.govorun.swipecore.SwipeCandidate
import ru.govorun.swipecore.SwipeContextScorer
import ru.govorun.swipecore.SwipeEncoder
import ru.govorun.swipecore.WordIndex

data class TracePoint(val x: Double, val y: Double, val time: Double)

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
    private val usage = if (language == "ru") RussianSwipeVocabulary(context.assets) else null
    private val exclusions = usage?.exclusions
    private val evidence by lazy { checkNotNull(usage).evidence(wordCount) }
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
        passageMargin: ((String, String) -> Double)? = null, alignSearch: Boolean = false,
        swipeScores: ((List<String>) -> DoubleArray?)? = null,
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
        val leader = result.candidates.firstOrNull()
        val rejected = leader?.takeIf { it.id in checkNotNull(exclusions) && !userWord(it.word) }
        if (rejected != null && rejected.word.length !in 2..3) {
            // A misdecoded subtitle token cannot safely be replaced by its runner-up.
            return Result(emptyList(), null)
        }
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
        val baseline = result.baselineWord?.let(::spelling)?.takeIf { it != rejected?.word && eligible(it) }
        val preferred = if (restoreBoundaries && leader != null && visible.firstOrNull() == leader.word) {
            repeatedLetterChoice(result.candidates, result.contextBoosts, { vocabulary?.id(it) != null }) {
                !userWord(it) && spelling(it) == it && eligible(it) && permitted(it)
            }
        } else null
        val selected = preferred ?: if (restoreBoundaries && history.isNotEmpty() && passageMargin != null) {
            passageChoice(result.candidates, visible, result.contextBoosts, points, bounds, {
                !userWord(it) && spelling(it) == it && known(it) && permitted(it)
            }, passageMargin)
        } else null
        val rankedVisible = if (selected == null) visible else
            (listOf(selected) + visible.filterNot { it == selected }).take(3)
        val original = if (learned.isEmpty()) rankedVisible else preferRepeat(
            keepSwipeEnding(rankedVisible, baseline, points, bounds) { it in learned }, learnedRepeat())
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
        // A rounded turn can lose the entire prefix before the beam is ranked.
        // Preserve the usual winner as an option and never override a personal
        // choice, a restored boundary, or a more specific correction.
        val allowAlignment = restoreBoundaries || (alignSearch && history.isEmpty())
        val lex = vocabulary
        val uncommon = if (restoreBoundaries && lex != null && rejected == null && leader != null &&
            leader.id >= 0 && evidence.sparse(leader.id) && !known(firstChoice) &&
            firstChoice == leader.word && firstChoice == result.baselineWord &&
            pathChoice == null && selected == null && boundary == null &&
            '-' !in firstChoice && words.none(::userWord) && permitted(firstChoice)) {
            uncommonSwipe(russian, result, words, points, bounds, lex, history.isNotEmpty() && swipeScores != null) { id, word ->
                id >= 0 && '-' !in word && id !in checkNotNull(exclusions) && !userWord(word) &&
                    spelling(word) == word && known(word) && eligible(word) && permitted(word)
            }
        } else null
        val recovered = if (allowAlignment && pathChoice == null && selected == null &&
            boundary == null && leader != null && firstChoice == leader.word && words == visible &&
            '-' !in firstChoice && !userWord(firstChoice) && permitted(firstChoice)) {
            val scorer = if (swipeScores is SwipeContextScorer && uncommon != null)
                uncommon.include(swipeScores) else swipeScores
            russian.longAlternative(result, x, y, time, boxes, history, scorer)?.let { (id, word) ->
                word.takeIf { id !in checkNotNull(exclusions) && !userWord(it) && spelling(it) == it &&
                    known(it) && eligible(it) && permitted(it) }
            }
        } else null
        // A short common answer can ignore turns that identify a saved spelling.
        // Leave the model alone when context, a compound or a prior choice won.
        val personalChoice = if (restoreBoundaries && (learned.isNotEmpty() || explicitWords.isNotEmpty()) &&
            pathChoice == null && recovered == null && selected == null && boundary == null &&
            firstChoice == leader?.word && !userWord(firstChoice) && firstChoice.all(Char::isLetter) &&
            firstChoice == result.baselineWord) {
            val shape = swipeAnchorWord(points, bounds, preserveReversals = true)
            if (shape != null && shape.length > firstChoice.length && shape.length in 5..14 && !known(shape)) {
                val prefix = shape.take(2)
                val entries = if (learned.isEmpty()) emptySequence() else personal.explicitMatches(prefix)
                uniqueSavedNeighbor(shape, entries + explicitWords.asSequence()) { a, b ->
                    vocabulary?.horizontalNeighborDirection(a, b) != null
                }?.takeIf { eligible(it) && permitted(it) }
            } else null
        } else null
        // The beam can consist entirely of short spellings. Only revisit its
        // unmodified, unpersonalized winner. Keep the other reading in slot two.
        val omission = if (restoreBoundaries && pathChoice == null && recovered == null && personalChoice == null &&
            selected == null && boundary == null && words == visible && firstChoice == leader?.word &&
            firstChoice == result.baselineWord && (result.contextBoosts[firstChoice] ?: 0.0) <= 0.0 &&
            firstChoice.length in 3..6 && words.none { '-' in it || userWord(it) } && permitted(firstChoice)) {
            vocabulary?.swipeOmission(firstChoice, points, bounds)?.takeIf {
                val id = russian.dictionaryId(it.word)
                id >= 0 && id !in checkNotNull(exclusions) && !userWord(it.word) &&
                    spelling(it.word) == it.word && eligible(it.word) && permitted(it.word)
            }
        } else null
        val aligned = pathChoice ?: personalChoice ?: uncommon?.jointChoice ?: recovered ?:
            omission?.takeIf { it.prefer }?.word ?: firstChoice
        val opening = if (restoreBoundaries && history.isEmpty() && lex != null && firstChoice == leader?.word &&
            words == visible && selected == null && boundary == null && omission == null && personalChoice == null &&
            (firstChoice.length == 3 || (result.candidates.getOrNull(1)?.score ?: Double.NEGATIVE_INFINITY) >= leader.score - 1) &&
            words.none { '-' in it || userWord(it) }) {
            fun count(word: String) = if (!permitted(word)) 0 else lex.id(word)?.let(lex::frequency) ?: 0
            fun ordinary(word: String) = lex.id(word)?.let(lex::word) == word
            val passage = if (aligned == firstChoice) openingPassage(result.candidates, visible, points, bounds, ::count) else null
            passage ?: ambiguousTurnChoice(result.candidates, visible, aligned, ::count, ::ordinary)
                ?: if (aligned == firstChoice) openingKeyChoice(result.candidates, visible, points, bounds, ::count, ::ordinary) else null
        } else null
        val chosen = opening ?: aligned
        val ordered = when {
            chosen != firstChoice -> (listOf(chosen) + words.filterNot { it.equals(chosen, true) }).take(3)
            omission != null -> (listOf(chosen, omission.word) + words).distinct().take(3)
            else -> words
        }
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
        val runnerUp = result.candidates.getOrNull(1)
        val endings = if (leader != null && leader.id >= 0 && runnerUp != null && runnerUp.id >= 0 &&
            offered === ordered && alternate == null
        ) offered.withCloseEnding(leader.word, runnerUp.word, leader.score - runnerUp.score) else offered
        val suggestions = if (endings !== offered && runnerUp != null &&
            runnerUp.id !in checkNotNull(exclusions) && !known(runnerUp.word) &&
            spelling(runnerUp.word) == runnerUp.word && permittedSpelling(runnerUp.word) &&
            offered.none { '-' in it || userWord(it) }
        ) endings else offered
        // The beam predates contextual review. Only the last ordinary slot
        // may be replaced. Preserve alternate spellings and user choices.
        val third = if (suggestions === ordered && alternate == null && personalChoice == null &&
            result.candidates.none { it.id < 0 } && ordered.none { '-' in it || userWord(it) }
        ) {
            russian.thirdAlternative(result, ordered) { id, word ->
                id !in checkNotNull(exclusions) && '-' !in word && !userWord(word) &&
                    spelling(word) == word && known(word) && permittedSpelling(word) &&
                    ordered.none { WordIndex.fold(it) == WordIndex.fold(word) }
            }
        } else null
        val shown = if (third == null) suggestions else listOf(suggestions[0], suggestions[1], third)
        if (rejected == null) {
            if (uncommon != null && firstChoice == shown.firstOrNull() &&
                personalChoice == null && shown.none(::userWord)) {
                val next = uncommon.choice(if (result.canScoreContinuations) swipeScores else null,
                    allowRunnerUp = alternate == null && words.getOrNull(1) == shown.getOrNull(1))
                if (next != null) {
                    // Keep the original reading in reach and preserve compound alternatives.
                    val variant = alternate?.takeIf(::permittedSpelling)
                    val side = shown.drop(1).sortedBy { '-' !in it }
                    return Result((listOfNotNull(next, firstChoice, variant) + side).distinct().take(3), baseline)
                }
            }
            // Both readings already passed the normal filters. Retain all side suggestions.
            if (restoreBoundaries && leader != null && leader.id >= 0 &&
                shown.getOrNull(1) == leader.word && alternate == null && personalChoice == null &&
                (history.isNotEmpty() || leader.word.length > shown[0].length) &&
                confirmsSwipeSegment(leader.word, shown[0], points, bounds) &&
                (leader.word.length == shown[0].length || known(leader.word)) &&
                shown.take(2).all { '-' !in it && !userWord(it) && permitted(it) }) {
                return Result(listOf(leader.word, shown[0]) + shown.drop(2), baseline)
            }
            return Result(shown, baseline, alternate?.takeIf { eligible(it) && it !in shown })
        }

        // A short beam leader can still point to a complete word in route review.
        // Removing the leader before that review would also lose its alternatives.
        val blocked = checkNotNull(exclusions)
        val fallback = result.candidates.asSequence().drop(1).filter {
            it.id !in blocked || userWord(it.word)
        }.map { spelling(it.word) }.filter { known(it) && eligible(it) && permitted(it) }
        val safe = withoutShortLeader(rejected.word, shown, fallback) { remaining ->
            if (!restoreBoundaries || remaining.any { userWord(it) || '-' in it }) null
            else vocabulary?.shortSwipeAlternative(rejected.word.length, remaining.firstOrNull(), points, bounds)?.takeIf {
                val id = russian.dictionaryId(it)
                id >= 0 && id !in blocked && spelling(it) == it && eligible(it) && permitted(it)
            }
        }
        return Result(safe, baseline, alternate?.takeIf { it != rejected.word && eligible(it) && it !in safe })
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
    val anchors = swipeAnchors(points, bounds, tolerance, preserveReversals) ?: return null
    if (anchors.size < 3) return null
    val word = StringBuilder()
    for (point in anchors) {
        val key = bounds.entries.singleOrNull { insideSwipeKey(point, it.value, inset = .25) }?.key ?: return null
        if (word.lastOrNull() != key) word.append(key)
    }
    return word.toString().takeIf { it.length >= 3 }
}

internal fun swipeAnchors(
    points: List<TracePoint>, bounds: Map<Char, FloatArray>, tolerance: Double = .35,
    preserveReversals: Boolean = true,
): List<TracePoint>? {
    if (points.size < 3) return null
    val size = bounds.values.firstOrNull() ?: return null
    val width = (size[2] - size[0]).toDouble()
    val height = (size[3] - size[1]).toDouble()
    if (width <= 0 || height <= 0) return null
    val anchors = mutableListOf(points.first())

    // Every split guarantees another anchor. Reject impossible paths
    // before chasing a chain of splits on a high-rate input device.
    fun collect(start: Int, end: Int, depth: Int): Boolean {
        if (anchors.size == 32 || depth >= 32) return false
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
        if (farthest >= 0) return collect(start, farthest, depth + 1) && collect(farthest, end, depth + 1)
        anchors.add(to)
        return true
    }

    return if (collect(0, points.lastIndex, 0)) anchors else null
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
