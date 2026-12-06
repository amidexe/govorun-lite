// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import ru.govorun.keyboard.BackspaceEditing
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.PersonalDictionary
import ru.govorun.keyboard.ui.MAX_KEYBOARD_SUGGESTIONS

internal const val KEY_AUTO_CORRECT = "keyboard_auto_correct"

/** One queued latest request; stale spelling scans stop instead of delaying the next key. */
internal class TypedSuggestionWorker(
    private val context: Context,
    private val properNames: RussianProperNames,
    sharedProfanityFilter: () -> KeyboardProfanityFilter,
) : AutoCloseable {
    // Word-boundary results are needed by the next tap. Keep this thread below the editor, ahead of background learning.
    private val worker = KeyboardWorkers.single("KeyboardSuggestions", Process.THREAD_PRIORITY_BACKGROUND / 2)
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    private val profanityFilter by lazy(sharedProfanityFilter)
    private data class Boundary(val language: String, val input: BackspaceEditing.TypedEvidence,
        val personalize: Boolean, val profanity: Boolean, val personalGeneration: Long) {
        @Volatile var decision: BoundaryDecision? = null
    }
    data class BoundaryDecision(val replacement: String?)
    private val correctionData = TypingDictionaries(context, worker) { profanityFilter }
    private val dictionaries = mutableMapOf<String, TypedDictionary>()
    @Volatile private var boundary: Boundary? = null
    private val submit = Runnable { pending?.let { task -> worker.execute(task) }; pending = null }
    private var pending: Runnable? = null
    private var requestedAnchor: String? = null

    fun expectsContinuationAfter(word: String) = word.equals(requestedAnchor, ignoreCase = true)

    fun prepareAutoCorrection(language: String) = correctionData.prefetch(language)
    fun activateLanguage(language: String) { correctionData.activate(language) }

    fun prepareBoundary(language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean, profanity: Boolean) {
        val generation = if (personalize) PersonalDictionary.profile(context).feedback.generation() else 0L
        val request = Boundary(language, boundaryEvidence(language, input), personalize, profanity, generation)
        if (request == boundary) return
        boundary = request
        worker.execute {
            if (boundary === request)
                request.decision = BoundaryDecision(autoCorrect(language, request.input, personalize, profanity) {
                    boundary !== request
                })
        }
    }

    private fun boundaryEvidence(language: String, input: BackspaceEditing.TypedEvidence) =
        if (language == "en" && input.history.isNotEmpty()) input.copy(history = emptyList()) else input

    private fun matchingBoundary(language: String, evidence: BackspaceEditing.TypedEvidence,
        personalize: Boolean, profanity: Boolean) = boundary?.takeIf { it.language == language && it.input == evidence &&
            it.personalize == personalize && it.profanity == profanity &&
            (!personalize || it.personalGeneration == PersonalDictionary.profile(context).feedback.generation()) }

    fun commitBoundary(language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean,
        profanity: Boolean): String? {
        val evidence = boundaryEvidence(language, input)
        val request = matchingBoundary(language, evidence, personalize, profanity)
        request?.decision?.let { return it.replacement }
        val full = correctionData.ready(language)
        if (full != null) {
            val deadline = System.nanoTime() + 2_000_000L
            val replacement = autoCorrect(language, evidence, personalize, profanity, foreground = true) {
                request?.decision != null || System.nanoTime() >= deadline
            }
            request?.decision?.let { return it.replacement }
            if (replacement != null || System.nanoTime() < deadline) return replacement
            // The primary dictionary has no split flags. Keep the bounded exact lookup available
            // when the foreground ranking budget expires before the background decision is ready.
            val word = evidence.word
            full.ranker?.exactNegativeSplit(word)?.let { split ->
                if (word.drop(1).none(Char::isUpperCase) && profanityFilter.visible(word, profanity))
                    return permittedSpelling(full, language, word, split, personalize, profanity, false)
            }
        }
        // The primary spelling check is available even if the contextual model is still opening.
        return autoCorrect(language, evidence, personalize, profanity, foreground = true, primaryOnly = true)
    }

    fun preferredBoundaryKey(language: String, prefix: String, letter: Char) =
        correctionData.ready(language)?.wordEnd?.preferredKey(prefix, letter)

    fun englishSpaceBias(prefix: String, letter: Char) =
        correctionData.ready("en")?.wordEnd?.englishSpaceBias(prefix, letter) ?: 0f

    fun discardBoundary() { boundary = null }

    private fun autoCorrect(language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean,
        profanity: Boolean, foreground: Boolean = false, primaryOnly: Boolean = false,
        cancelled: () -> Boolean = { false }): String? {
        val original = input.word
        val full = if (primaryOnly) null else correctionData.ready(language)
        val data = full ?: correctionData.base(language) ?: return null
        if (full == null) initialCorrection(data, language, input, personalize, profanity)?.let { return it }
        if (original.drop(1).any(Char::isUpperCase) || !profanityFilter.visible(original, profanity)) return null
        val russian = language == "ru"
        val neighbors = if (russian || original.length == 3) input.neighbors else emptyList()
        val hyphen = data.hyphens?.correction(original, adjacentTap = true)
        val adjacent = if (input.adjacentWord) input.history else emptyList()
        val caseForm = data.cases?.governedForm(original, adjacent, onCommit = true)
            ?: data.cases?.capitalizedName(original, adjacent.lastOrNull())
        val common = if (caseForm?.equals(original, ignoreCase = true) == true)
            data.ranker?.commonBeforeCapitalization(original, adjacent, input.taps, cancelled) else null
        val name = caseForm.takeIf { common == null }
        val infinitive = if (russian) data.lexicon?.let { it.restoredInfinitiveId(original)?.let(it::word) } else null
        // Only the final measured key and the governing preposition are needed here, even on a rapid space.
        val ending = if (adjacent.isNotEmpty() && original.length in 4..14 && input.taps.size == original.length && !cancelled()) {
            val raw = TypedLexicon.key(original)
            data.cases?.neighboringEnding(raw, adjacent.last(), input.taps.last())
                ?.takeIf { data.ranker?.unlistedSpelling(raw, protectPlaces = true) == true }
        } else null
        val proposed = (common ?: name ?: hyphen ?: infinitive ?: ending ?: if (data.ranker != null) {
            data.ranker.replacement(original, input.history, neighbors, !foreground, input.taps, input.rapidPair, cancelled)
                ?: data.ranker.measuredFallback(original, input.taps, adjacent.lastOrNull(), input.rapidRun, cancelled)
        } else data.lexicon?.let { lexicon ->
            lexicon.automaticCorrection(original, weighted = russian, touchNeighbors = neighbors,
                quickTranspositions = foreground && !russian, expired = cancelled)
                ?: lexicon.tapCorrection(original, input.taps, cancelled)
        }) ?: return if (full != null && !cancelled()) initialCorrection(data, language, input, personalize, profanity) else null
        val replacement = if (russian && proposed.any(Char::isWhitespace)) {
            data.ranker?.resolveProposedSplit(original, proposed, input.taps, cancelled) ?: return null
        } else proposed
        if (cancelled()) return null
        return permittedSpelling(data, language, original, replacement, personalize, profanity, name != null)
    }

    private fun initialCorrection(data: CorrectionData, language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean, profanity: Boolean): String? {
        if (language != "ru") return null
        val replacement = data.initial?.replacement(input) ?: return null
        val word = input.word
        if (word.drop(1).any(Char::isUpperCase) || !profanityFilter.visible(word, profanity)) return null
        if (data.ranker?.unlistedSpelling(TypedLexicon.key(word), verifyFragments = true, protectPlaces = true) == false) return null
        return permittedSpelling(data, language, word, replacement, personalize, profanity, false)
    }

    private fun permittedSpelling(data: CorrectionData, language: String, original: String, replacement: String,
        personalize: Boolean, profanity: Boolean, restoresName: Boolean): String? {
        if (data.lexicon?.predictions?.allows(replacement) == false) return null
        if (!profanityFilter.permitsReplacement(original, replacement, profanity)) return null
        if (KeyboardLearning.ignored(context, replacement)) return null
        if (personalize && !KeyboardLearning.ignored(context, original)) {
            // Earlier versions could learn a known name in lowercase simply by leaving it uncorrected.
            if (!restoresName && data.vocabulary.words.contains(original)) return null
            if (data.feedback.prefersLiteral(language, original, replacement)) return null
        }
        val spelling = if (language == "ru") {
            data.lexicon?.predictions?.display(replacement) ?: replacement
        } else replacement.lowercase(Locale.ROOT)
        return if (original.firstOrNull()?.isUpperCase() == true) spelling.replaceFirstChar(Char::uppercase) else spelling
    }

    fun cancel() {
        generation.incrementAndGet()
        main.removeCallbacks(submit)
        pending = null
        requestedAnchor = null
    }

    fun request(language: String, prefix: String, textContext: KeyboardTextContext.Context, type: Int, personalize: Boolean,
        profanity: Boolean, capitals: Boolean, taps: List<List<TypedLexicon.TapOption>>,
        correctionInput: BackspaceEditing.TypedEvidence?, checkDictionaryWord: Boolean, readLearnedWords: Boolean,
        deliver: (List<String>, List<String>, String?, Boolean, Boolean) -> Unit) {
        cancel()
        val request = generation.get()
        val personal = if (personalize && textContext.allowsPersonalContinuations)
            PersonalDictionary.profile(context).continuations else null
        val personalGeneration = personal?.generation()
        if (personal != null && prefix.isEmpty()) requestedAnchor = textContext.personalHistory.lastOrNull()
        pending = Runnable {
            if (generation.get() != request) return@Runnable
            val data = correctionData.contextual(language) ?: return@Runnable
            val dictionary = dictionaries.getOrPut(language) {
                val wordContext = if (language == "ru") TypingCompletionData.context(context.assets) else null
                val conversation = if (language == "ru") TypingCompletionData.conversation(context.assets) else null
                TypedDictionary(context, language, data.lexicon, wordContext, conversation, data.hyphens)
            }
            val display = properNames.formatter(language, type)
            val protectName = prefix.length > 1 && prefix.first().isUpperCase() &&
                display(prefix.lowercase(Locale.ROOT)).firstOrNull()?.isUpperCase() == true
            val contextAllowsVulgar = prefix.isNotEmpty() || textContext.history.any { !profanityFilter.allows(it) }
            val hidden = KeyboardLearning.hiddenWords(context)
            fun visible(word: String) = profanityFilter.visible(word, profanity, contextAllowsVulgar)
            fun allowed(word: String) = word.lowercase(Locale.ROOT) !in hidden && visible(word)
            val personalHistory = personal?.let { data.vocabulary.context(textContext.personalHistory, ::allowed) }
            val hiddenHere = if (prefix.isEmpty() && personalHistory != null)
                runCatching { personal?.hiddenAfter(personalHistory.words, personalHistory.privateWords).orEmpty() }.getOrDefault(emptySet())
            else emptySet()
            fun allowedHere(word: String) = allowed(word) && TypedLexicon.key(word) !in hiddenHere
            val personalNext = personal?.let { model ->
                val history = requireNotNull(personalHistory)
                model.predictions(history.words, prefix, history.privateWords, limit = 2) { word ->
                    allowedHere(word) && data.vocabulary.recognizes(word)
                }
            }.orEmpty()
            val completions = if (textContext.lookup) dictionary.lookupCompletions(prefix, readLearnedWords) {
                visible(it)
            } else emptyList()
            val nextWords = if (language == "ru" && prefix.isEmpty() && !textContext.lookup &&
                textContext.predictionHistory.isNotEmpty()) {
                TypingCompletionData.dialogue(context.assets)
                    ?.after(textContext.predictionHistory, textContext.opening)?.filter(::allowedHere)
            } else null
            val phraseCompletions = if (language == "ru" && !textContext.lookup && prefix.length >= 2 &&
                textContext.personalHistory.size >= 2 && personalNext.isEmpty() && !protectName)
                TypingCompletionData.dialogue(context.assets)?.complete(textContext.personalHistory, prefix).orEmpty()
            else emptyList()
            val result = if (completions.isNotEmpty()) TypedDictionary.Result(completions)
            else dictionary.suggest(prefix, readLearnedWords, textContext.history, if (language == "ru") taps else emptyList(),
                protectExactSpelling = protectName, opening = textContext.opening, personalNext = personalNext,
                nextWords = nextWords, caseHistory = textContext.personalHistory, phraseCompletions = phraseCompletions,
                permitted = { visible(it) && TypedLexicon.key(it) !in hiddenHere }) {
                generation.get() != request
            }
            if (generation.get() != request) return@Runnable
            fun rejected(word: String) = personalize && prefix.length >= 2 &&
                data.feedback.prefersLiteral(language, prefix, word)
            val replacement = correctionInput?.let { matchingBoundary(language, boundaryEvidence(language, it), personalize, profanity)?.decision }?.replacement
            val extra = if (correctionInput != null && replacement == null && completions.isEmpty() && !protectName &&
                result.words.none { !it.equals(prefix, ignoreCase = true) }) {
                data.ranker?.alternatives(prefix, taps) { generation.get() != request }.orEmpty()
                    .filter { it.count >= 15 && it.cost <= minOf(95, prefix.length * 7) }
                    .map { it.word }.filter { allowed(it) && data.lexicon?.predictions?.allows(it) != false }.take(2)
            } else emptyList()
            val allowed = (result.words + extra).filter { visible(it) && !rejected(it) }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .sortedBy { profanityFilter.demoted(it, prefix) }
            val planned = replacement?.lowercase(Locale.ROOT)?.takeIf {
                it.none(Char::isWhitespace) && !KeyboardLearning.ignored(context, it) &&
                    visible(it) && !profanityFilter.demoted(it, prefix) && !rejected(it)
            }
            val alternative = result.recommendation?.takeIf {
                it in allowed && !profanityFilter.demoted(it, prefix) && !rejected(it)
            }
            val literalVisible = allowed.any { it.equals(prefix, ignoreCase = true) }
            val showLiteral = !KeyboardLearning.ignored(context, prefix) && visible(prefix)
            val completion = result.caseCompletion?.takeIf {
                it == allowed.firstOrNull() && !profanityFilter.demoted(it, prefix) && !rejected(it)
            }
            val first = completion ?: replacement?.takeIf { planned != null && it != prefix && it.equals(prefix, ignoreCase = true) }
            val leading = when {
                first != null -> listOfNotNull(first, prefix.takeIf { showLiteral }, planned)
                planned != null -> listOfNotNull(prefix.takeIf { showLiteral }, planned)
                alternative != null && !literalVisible && showLiteral -> listOf(prefix, alternative)
                else -> emptyList()
            }
            val words = if (leading.isEmpty()) allowed else (leading + allowed)
                .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
            val formatted = words.map {
                if (it == planned && replacement != null) replacement
                else if (capitals) it.uppercase(java.util.Locale.ROOT)
                else if (it in result.personalSpellings && prefix.firstOrNull()?.isUpperCase() != true)
                    data.cases?.capitalizedName(it, textContext.history.lastOrNull()) ?: it
                else if (prefix.firstOrNull()?.isUpperCase() == true) display(it).replaceFirstChar(Char::uppercase)
                else display(it)
            }
            val exact = if (personalize && !textContext.lookup && prefix.length >= 2)
                PersonalSpellings.completions(PersonalDictionary.profile(context).spellings(language), prefix, ::allowed)
            else emptyList()
            val combined = if (exact.isEmpty()) null else (exact + formatted).zip(exact + words)
                .distinctBy { it.first }.take(MAX_KEYBOARD_SUGGESTIONS)
            val unknownWord = checkDictionaryWord && isUnlistedWord(context.assets, language, prefix)
            main.post {
                if (generation.get() == request && personal?.generation() == personalGeneration)
                    deliver(combined?.map { it.first } ?: formatted, combined?.map { it.second } ?: words,
                        planned?.let { formatted.getOrNull(words.indexOf(it)) }, first != null, unknownWord)
            }
        }
        main.post(submit)
    }

    override fun close() { discardBoundary(); cancel(); worker.shutdownNow(); correctionData.close() }

}
