// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.os.Handler
import android.os.Process
import java.util.Locale
import java.util.concurrent.CompletableFuture
import ru.govorun.keyboard.BackspaceEditing
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.PersonalDictionary

internal fun hasCompetingCompletions(prefix: String, words: List<String>): Boolean {
    val key = TypedLexicon.key(prefix)
    return prefix.isNotEmpty() && words.count { it.length > prefix.length && TypedLexicon.key(it).startsWith(key) } >= 2
}

// With several literal completions, a measured tap can justify one substitution.
// Older whole-word decisions may change several letters. Keep those out of the prefix row.
private fun singleKeyChange(prefix: String, suggestion: String): Boolean {
    if (prefix.length !in 2..3 || prefix.length != suggestion.length) return false
    return prefix.indices.count { !prefix[it].equals(suggestion[it], ignoreCase = true) } == 1
}

internal fun permitsBoundaryWithCompletions(language: String, prefix: String, hasCompletions: Boolean,
    replacement: String?, measuredSuggestion: String? = null): Boolean {
    if (!hasCompletions) return true
    if (language != "ru") return false
    if (measuredSuggestion != null && singleKeyChange(prefix, measuredSuggestion)) return true
    if (replacement == null) return false
    if (replacement.equals(prefix, ignoreCase = true)) return true
    if (prefix.length > 3 || replacement.length != prefix.length) return false
    val left = prefix.lowercase(Locale.ROOT)
    val right = replacement.lowercase(Locale.ROOT)
    val first = left.indices.firstOrNull { left[it] != right[it] } ?: return false
    return first < left.lastIndex && left[first] == right[first + 1] &&
        left[first + 1] == right[first] &&
        left.regionMatches(first + 2, right, first + 2, left.length - first - 2)
}

internal fun hasFrequentShortTransposition(prefix: String, lexicon: TypedLexicon?, lexicalId: Int?): Boolean =
    prefix.length == 3 && lexicon != null && (lexicalId == null || lexicon.frequency(lexicalId) <= 8) &&
        (0..1).any { at ->
            val swapped = prefix.substring(0, at) + prefix[at + 1] + prefix[at] + prefix.substring(at + 2)
            lexicon.id(swapped)?.let { lexicon.frequency(it) >= 50_000 } == true
        }

// The boundary task runs independently. With a sparse stem it can contain a
// common whole word the much longer completions would otherwise hide.
internal fun CorrectionData.awaitPrefixReading(
    prefix: String, lexicalId: Int?, result: TypedDictionary.Result, listed: Boolean, preceding: String? = null,
): Boolean {
    if (listed && canReviewRareWord(prefix, lexicalId, preceding)) return true
    if (!listed && prefix.length >= 4 && lexicon?.competingStem(prefix) != null) return true
    if (hasFrequentShortTransposition(prefix, lexicon, lexicalId)) return true
    val key = TypedLexicon.key(prefix)
    if (hyphens?.mayHaveReadings(key) == true) return true
    if (prefix != key || listed || key.length !in 4..5 || lexicon == null || result.personalSpellings.isNotEmpty() ||
        result.caseCompletionIsGoverned) return false
    val first = result.words.firstOrNull() ?: return false
    return first.length > key.length && TypedLexicon.key(first).startsWith(key) &&
        lexicon.contextId(first)?.let { lexicon.frequency(it) < MIN_NEIGHBOR_FREQUENCY } == true
}

/** Prepares a spelling decision for the active word and resolves it when Space is pressed. */
internal class TypedBoundaryCorrection(
    private val context: Context,
    private val correctionData: TypingDictionaries,
    private val main: Handler,
    private val sharedProfanityFilter: () -> KeyboardProfanityFilter,
) {
    private val boundaryWorker = KeyboardWorkers.single("KeyboardWordBoundary", Process.THREAD_PRIORITY_DEFAULT)
    private val profanityFilter get() = sharedProfanityFilter()
    @Volatile private var boundary: Boundary? = null

    data class Boundary(val language: String, val input: BackspaceEditing.TypedEvidence,
        val personalize: Boolean, val profanity: Boolean, val personalGeneration: Long,
        val system: SystemDictionaryWords.Language = SystemDictionaryWords.Language.EMPTY) {
        val completion = CompletableFuture<BoundaryDecision>()
        val decision get() = completion.getNow(null)
    }
    data class BoundaryDecision(val replacement: String?, val suggestion: String? = replacement,
        val spaceOnly: Boolean = false, val otherReading: String? = null, val comparedStem: Boolean = false,
        val manualStem: String? = null) {
        fun forDelimiter(space: Boolean) = replacement.takeIf { space || !spaceOnly }
    }

    fun prepareBoundary(language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean, profanity: Boolean,
        system: SystemDictionaryWords.Language = SystemDictionaryWords.Language.EMPTY) {
        val generation = if (personalize) PersonalDictionary.profile(context).feedback.generation() else 0L
        val request = Boundary(language, boundaryEvidence(language, input), personalize, profanity, generation, system)
        val previous = boundary
        if (request == previous) return
        boundary = request
        previous?.completion?.complete(BoundaryDecision(null))
        val calculate = Runnable {
            if (boundary !== request) return@Runnable
            var replacement: String? = null
            var suggestion: String? = null
            var otherReading: String? = null
            var spaceOnly = false
            var comparedStem = false
            var manualStem: String? = null
            try {
                val cancelled = { boundary !== request }
                val data = correctionData.ready(language)
                val readings = unresolvedInitial(data, language, request.input)
                if (readings != null && data != null) {
                    fun checked(text: String) = permittedSpelling(data, language, input.word, text, personalize, profanity, false)
                    suggestion = checked(readings.split)
                    otherReading = checked(readings.word)
                    return@Runnable
                }
                var alternative: String? = null
                replacement = autoCorrect(language, request.input, personalize, profanity,
                    offer = { if (alternative == null) alternative = it }, cancelled = cancelled,
                    readings = { word, compound -> suggestion = word; otherReading = compound })
                if (otherReading != null) return@Runnable
                suggestion = replacement
                // Only a completed background check may extend the default decision. A fast
                // delimiter never waits for the extra candidates, and punctuation stays literal.
                if (language == "ru" && replacement == null && input.word.length in 2..3 &&
                    (input.adjacentWord || input.afterComma) && !cancelled()) {
                    val data = correctionData.ready(language)
                    val choice = data?.ranker?.shortNeighbors?.choose(input.word, input.history, input.taps,
                        if (input.word.length == 2) input.rapidPair else input.rapidRun, input.afterComma, cancelled)
                    if (choice != null && !cancelled() && !data.vocabulary.containsLearnedWord(input.word) &&
                        profanityFilter.visible(input.word, profanity)) {
                        suggestion = permittedSpelling(data, language, input.word, choice.word, personalize, profanity, false)
                        if (choice.automatic) {
                            replacement = suggestion
                            spaceOnly = true
                        }
                    }
                }
                if (replacement == null && language == "ru" && request.input.word.length >= 5 && !cancelled()) {
                    val word = request.input.word
                    val data = correctionData.ready(language)
                    if (word.drop(1).none(Char::isUpperCase) && data?.ranker != null) {
                        // This dedicated worker is cancelled by the next edit. The bounded
                        // searches must finish before caching a negative answer. A scheduling
                        // pause is not evidence against a split. Space never waits for this.
                        val phrase = data.ranker.editedSpacePair(word, request.input.history, cancelled)
                        if (phrase != null && !cancelled()) {
                            suggestion = permittedSpelling(data, language, word, phrase.text, personalize, profanity, false)
                            if (phrase.supportedByContext) replacement = suggestion
                        }
                        if (phrase?.supportedByContext != true && (phrase == null || suggestion != null) &&
                            request.input.taps.size == word.length && !input.retypedSuffix &&
                            !system.contains(word) && !cancelled()) {
                            // Stay on the background worker and share the original deadline.
                            val joined = data.ranker.confirmSpaceRecovery(word, request.input.history, data.cases,
                                TypingCompletionData.readyContextRanker()?.counts, phrase?.text, cancelled)
                            if (joined != null && !cancelled() && !data.vocabulary.containsLearnedWord(word)) {
                                if (phrase == null)
                                    suggestion = permittedSpelling(data, language, word, joined, personalize, profanity, false)
                                replacement = suggestion
                                spaceOnly = true
                            }
                        }
                    }
                }
                if (language == "ru" && personalize && replacement == null && suggestion == null && !cancelled() &&
                    data?.ranker != null && !input.retypedSuffix && input.taps.size == input.word.length) {
                    val candidate = data.savedNeighbor(input.word, system)
                    if (candidate != null && !cancelled() && !KeyboardLearning.ignored(context, input.word) &&
                        data.feedback.rejectionCount(language, input.word, candidate) == 0) {
                        val checked = permittedSpelling(data, language, input.word, candidate, true, profanity, false)
                        if (checked != null) {
                            suggestion = checked
                            replacement = checked
                            spaceOnly = true
                            return@Runnable
                        }
                    }
                }
                val ranker = data?.ranker
                if (language == "ru" && ranker != null && suggestion == null && input.word.length == 4 &&
                    !input.retypedSuffix && !cancelled() && !system.contains(input.word)) {
                    val previous = input.history.lastOrNull()?.takeIf { input.adjacentWord }
                    val choice = ranker.shortTaps.parallelSlips(input.word, input.taps, previous, input.rapidRun, cancelled)
                    if (choice != null && !cancelled() && !data.vocabulary.containsLearnedWord(input.word) &&
                        !KeyboardLearning.ignored(context, input.word) && profanityFilter.visible(input.word, profanity) &&
                        (previous == null || data.cases?.incompatibleAfterPreposition(previous, choice.word,
                            allGovernedCases = true) != true)) {
                        suggestion = permittedSpelling(data, language, input.word, choice.word, personalize, profanity, false)
                        if (choice.automatic && alternative == null) {
                            replacement = suggestion
                            spaceOnly = true
                        }
                    }
                }
                if (suggestion == null && !cancelled()) suggestion = alternative
                if (language == "ru" && ranker != null && !cancelled()) {
                    val measured = input.adjacentWord && input.taps.size == input.word.length
                    val counts = TypingCompletionData.readyContextRanker()?.counts
                    if (input.word.length == 3 && measured && replacement != null) {
                        comparedStem = ranker.dictionary.confirmShortOmission(input.word, replacement, input.history, counts)
                        return@Runnable
                    }
                    if ((input.adjacentWord || input.afterComma) && !input.retypedSuffix &&
                        input.taps.size == input.word.length && input.word.length in 3..7) {
                        val confirmed = if (measured) ranker.confirmNeighbor(input.word, input.history,
                            input.taps, replacement, data.cases, counts, cancelled) else null
                        // A second reading can support a pending replacement, never displace it.
                        val contextual = confirmed?.let { ShortNeighborChoice(it, true) }
                            ?: ranker.shortReading(input.word, input.history, input.taps, input.afterComma,
                                data.cases, counts, cancelled)?.takeIf {
                                replacement == null || it.automatic && it.word == replacement
                            }
                        if (contextual != null && !cancelled() && !system.contains(input.word) &&
                            !data.vocabulary.containsLearnedWord(input.word) && !KeyboardLearning.ignored(context, input.word) &&
                            profanityFilter.visible(input.word, profanity)) {
                            val checked = permittedSpelling(data, language, input.word, contextual.word, personalize, profanity, false)
                            if (checked != null) {
                                if (checked != replacement) spaceOnly = true
                                suggestion = checked
                                replacement = checked.takeIf { contextual.automatic }
                                comparedStem = true
                                return@Runnable
                            }
                        }
                    }
                    val stem = ranker.dictionary.competingStem(input.word) ?: return@Runnable
                    val original = replacement
                    val previous = input.history.lastOrNull()
                    val chosen = ranker.chooseForStem(input.word, stem, input.history,
                        counts, original, measured, data.cases, cancelled)
                    if (original == null && chosen == null) return@Runnable
                    replacement = when {
                        chosen == null || cancelled() -> null
                        original != null -> original
                        previous != null && data.cases?.incompatibleAfterPreposition(previous, chosen,
                            allGovernedCases = true) == true -> null
                        !profanityFilter.visible(input.word, profanity) -> null
                        else -> permittedSpelling(data, language, input.word, chosen, personalize, profanity, false)
                    }
                    // Preserve a plausible edit as a tap target without granting it automatic status.
                    manualStem = original?.takeIf { replacement == null && it.length == input.word.length &&
                        it.all(Char::isLetter) && !it.equals(input.word, ignoreCase = true) }
                    suggestion = replacement
                    comparedStem = true
                }
            } finally {
                request.completion.complete(BoundaryDecision(replacement, suggestion, spaceOnly, otherReading, comparedStem, manualStem))
            }
        }
        if (correctionData.ready(language) != null) boundaryWorker.execute(calculate)
        else correctionData.afterPrefetch(language) {
            main.post { if (boundary === request) boundaryWorker.execute(calculate) }
        }
    }

    private fun unresolvedInitial(data: CorrectionData?, language: String, input: BackspaceEditing.TypedEvidence): InitialReadings? {
        val word = input.word
        if (language != "ru" || word.length !in 4..14 || !word[0].equals(word[1], ignoreCase = true) ||
            input.taps.size != word.length || data?.ranker == null) return null
        return data.ranker.unresolvedInitial(word, input.history.takeIf { input.adjacentWord }.orEmpty(),
            TypingCompletionData.readyContextRanker()?.counts, data.cases)
    }

    private fun boundaryEvidence(language: String, input: BackspaceEditing.TypedEvidence) =
        if (language == "en" && input.history.isNotEmpty()) input.copy(history = emptyList()) else input

    fun pendingDecision(language: String, input: BackspaceEditing.TypedEvidence,
        personalize: Boolean, profanity: Boolean): Boundary? =
        matchingBoundary(language, boundaryEvidence(language, input), personalize, profanity)

    private fun matchingBoundary(language: String, evidence: BackspaceEditing.TypedEvidence,
        personalize: Boolean, profanity: Boolean) = boundary?.takeIf { it.language == language && it.input == evidence &&
            it.personalize == personalize && it.profanity == profanity &&
            (!personalize || it.personalGeneration == PersonalDictionary.profile(context).feedback.generation()) }

    fun commitBoundary(language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean,
        profanity: Boolean, space: Boolean = false,
        system: SystemDictionaryWords.Language = SystemDictionaryWords.Language.EMPTY): String? {
        val evidence = boundaryEvidence(language, input)
        val request = matchingBoundary(language, evidence, personalize, profanity)?.takeIf { it.system === system }
        request?.decision?.let { return it.forDelimiter(space) }
        val full = correctionData.ready(language)
        // A fast delimiter must not bypass the background comparison or load context blocks on the UI thread.
        if (language == "ru" && (full ?: correctionData.base(language))?.lexicon?.competingStem(input.word) != null)
            return request?.decision?.forDelimiter(space)
        if (full != null) {
            if (unresolvedInitial(full, language, evidence) != null) return null
            val deadlineForTaps = System.nanoTime() + 1_000_000L
            val quick = decisiveMeasuredCorrection(full, language, evidence, personalize, profanity) {
                request?.decision != null || System.nanoTime() >= deadlineForTaps
            }
            request?.decision?.let { return it.forDelimiter(space) }
            if (quick != null && System.nanoTime() < deadlineForTaps) return quick
            val deadline = System.nanoTime() + 2_000_000L
            val replacement = autoCorrect(language, evidence, personalize, profanity, foreground = true) {
                request?.decision != null || System.nanoTime() >= deadline
            }
            request?.decision?.let { return it.forDelimiter(space) }
            if (replacement != null || System.nanoTime() < deadline) return replacement
            // Keep the exact lookups available when the foreground ranking budget expires.
            val word = evidence.word
            full.ranker?.exactNegativeSplit(word)?.let { split ->
                if (word.drop(1).none(Char::isUpperCase) && profanityFilter.visible(word, profanity))
                    return permittedSpelling(full, language, word, split, personalize, profanity, false)
            }
        }
        // The primary spelling check is available even if the contextual model is still opening.
        return autoCorrect(language, evidence, personalize, profanity, foreground = true, primaryOnly = true)
    }

    // A missed deadline at Space is not evidence that the user intended the joined spelling.
    // This check runs only on the delayed learning worker.
    fun hasExactMissingSpace(word: String, history: List<String>): Boolean {
        if (word.drop(1).any(Char::isUpperCase)) return false
        val data = correctionData.ready("ru") ?: return false
        val ranker = data.ranker ?: return false
        return ranker.exactNegativeSplit(word) != null || ranker.exactInitialSpaceSplit(word) != null ||
            ranker.exactRecordedPrepositionSplit(word, data.cases) != null ||
            ranker.exactSpaceSplit(word, history) { false } != null
    }

    fun prefersAdjacent(language: String, prefix: String, hit: Char, adjacent: Char, inset: Float) =
        correctionData.ready(language)?.wordEnd?.prefersAdjacent(prefix, hit, adjacent, inset) == true

    fun preferredBoundaryKey(language: String, prefix: String, letter: Char) =
        correctionData.ready(language)?.wordEnd?.preferredKey(prefix, letter)

    fun englishSpaceBias(prefix: String, letter: Char) =
        correctionData.ready("en")?.wordEnd?.englishSpaceBias(prefix, letter) ?: 0f

    fun discardBoundary() {
        val pending = boundary
        boundary = null
        pending?.completion?.complete(BoundaryDecision(null))
    }

    private fun autoCorrect(language: String, input: BackspaceEditing.TypedEvidence, personalize: Boolean,
        profanity: Boolean, foreground: Boolean = false, primaryOnly: Boolean = false,
        offer: ((String) -> Unit)? = null, readings: ((String, String) -> Unit)? = null,
        cancelled: () -> Boolean = { false }): String? {
        val original = input.word
        val full = if (primaryOnly) null else correctionData.ready(language)
        val data = full ?: correctionData.base(language) ?: return null
        if (full == null) initialCorrection(data, language, input, personalize, profanity)?.let { return it }
        if (!profanityFilter.visible(original, profanity)) return null
        val russian = language == "ru"
        if (!foreground && !cancelled())
            decisiveMeasuredCorrection(data, language, input, personalize, profanity, offer, cancelled)?.let { return it }
        val measured = input.taps.size == original.length
        if (russian && measured) data.ranker?.nameSpaceSplit(original, data.cases, data.yo, cancelled)?.let { split ->
            return permittedSpelling(data, language, original, split, personalize, profanity, false)
        }
        if (original.drop(1).any(Char::isUpperCase)) return null
        data.yo?.restore(original)?.let { proposed ->
            permittedSpelling(data, language, original, proposed, personalize, profanity, false)?.let { return it }
        }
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
        fun rankedWord(ranker: RussianCorrectionRanker) = ranker.replacement(
            original, input.history, neighbors, !foreground, input.taps, input.rapidPair, input.rapidRun, cancelled)
        val exact = if (common == null && name == null && hyphen == null && infinitive == null && ending == null) {
            data.ranker?.let {
                it.exactSpaceSplit(original, input.history, cancelled)
                    ?: (if (measured) it.addressSpaceSplit(original, data.cases, cancelled) else null)
                    ?: (if (measured || input.retypedSuffix) it.spaceBackoff(original, cancelled) else null)
                    ?: (if (measured) it.grammaticalCorrection(original, data.cases, cancelled) { rankedWord(it) } else null)
                    ?: it.prepositionSplit(original, measured, cancelled)
            }
        } else null
        if (exact != null && !cancelled())
            return permittedSpelling(data, language, original, exact, personalize, profanity, false)
        if (hyphen != null && common == null && name == null) {
            val selected = data.hyphens.automatic(original, hyphen, data.ranker, adjacent,
                TypingCompletionData.readyContextRanker()?.counts, competing = { rival ->
                    if (readings != null && !cancelled()) {
                        fun checked(text: String) = permittedSpelling(data, language, original, text, personalize, profanity, false)
                        val word = checked(rival)
                        val compound = checked(hyphen)
                        if (word != null && compound != null) readings(word, compound)
                    }
                }) { data.ranker?.let { rankedWord(it) } } ?: return null
            if (cancelled()) return null
            return permittedSpelling(data, language, original, selected, personalize, profanity, false)
        }
        val proposed = (common ?: name ?: infinitive ?: ending ?: if (data.ranker != null) {
            rankedWord(data.ranker)
                ?: data.ranker.measuredFallback(original, input.taps, adjacent.lastOrNull(), input.rapidRun, cancelled)
                ?: if (!foreground && measured && adjacent.isNotEmpty() && original.length in 8..14)
                    data.ranker.contextualSubstitution(original, adjacent, input.taps,
                        TypingCompletionData.readyContextRanker()?.counts, cancelled)?.takeUnless {
                        data.cases?.incompatibleAfterPreposition(adjacent.last(), it, allGovernedCases = true) == true
                    } else null
        } else data.lexicon?.let { lexicon ->
            lexicon.automaticCorrection(original, weighted = russian, touchNeighbors = neighbors,
                quickTranspositions = foreground && !russian, expired = cancelled)
                ?: lexicon.tapCorrection(original, input.taps, cancelled)
        }) ?: return if (full != null && !cancelled()) initialCorrection(data, language, input, personalize, profanity) else null
        if (language == "en" && data.lexicon?.allowsEnglishInitialEdit(
                original, proposed, input.neighbors.firstOrNull()) == false) return null
        val replacement = if (russian && proposed.any(Char::isWhitespace)) {
            data.ranker?.resolveProposedSplit(original, proposed, input.taps, cancelled,
                TypingCompletionData.readyContextRanker()?.counts) ?: return null
        } else proposed
        if (cancelled()) return null
        return permittedSpelling(data, language, original, replacement, personalize, profanity, name != null)
    }

    private fun decisiveMeasuredCorrection(data: CorrectionData, language: String, input: BackspaceEditing.TypedEvidence,
        personalize: Boolean, profanity: Boolean, offer: ((String) -> Unit)? = null, expired: () -> Boolean): String? {
        if (language != "ru" || input.taps.size != input.word.length || !profanityFilter.visible(input.word, profanity)) return null
        val ranker = data.ranker ?: return null
        val previous = input.history.lastOrNull()?.takeIf { input.adjacentWord }
        ranker.exactRecordedPrepositionSplit(input.word, data.cases)?.takeUnless {
            previous.equals(it.substringBefore(' '), ignoreCase = true)
        }?.let {
            return permittedSpelling(data, language, input.word, it, personalize, profanity, false)
        }
        val manual = offer?.let { publish ->
            { word: String ->
                permittedSpelling(data, language, input.word, word, personalize, profanity, false)?.let(publish)
                Unit
            }
        }
        // The delimiter has a wall-clock budget. The background request is
        // bounded by the search limits and cancelled on the next edit.
        val counts = TypingCompletionData.readyContextRanker()?.counts
        val decisive = ranker.decisiveNeighborReplacement(input.word, input.history, counts, expired, manual)
        val initial = ranker.initialKeyCorrection(input.word, input.history, counts, expired, manual, data.cases)?.takeIf {
            (' ' !in it || !previous.equals(it.substringBefore(' '), ignoreCase = true)) &&
                (decisive == null || TypedLexicon.key(decisive) == TypedLexicon.key(it.substringAfter(' ')))
        }
        val replacement = initial ?: decisive ?: ranker.measuredNeighborPair(input.word, input.history, input.taps,
            counts = counts,
            allowed = { word -> previous == null ||
                data.cases?.incompatibleAfterPreposition(previous, word, allGovernedCases = true) != true },
            expired = expired, offer = manual, cases = data.cases,
        ) ?: return null
        return permittedSpelling(data, language, input.word, replacement, personalize, profanity, false)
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
        val space = replacement.indexOf(' ')
        if (language == "ru" && space > 0 && original.none(Char::isWhitespace) &&
            data.cases?.incompatibleAfterPreposition(replacement.substring(0, space),
                replacement.substringAfter(' ').substringBefore(' '), allGovernedCases = true) == true) return null
        if (data.lexicon?.predictions?.allows(replacement) == false) return null
        if (!profanityFilter.permitsReplacement(original, replacement, profanity)) return null
        if (KeyboardLearning.ignored(context, replacement)) return null
        if (personalize && !KeyboardLearning.ignored(context, original)) {
            // Earlier versions could learn a known name in lowercase simply by leaving it uncorrected.
            if (!restoresName && data.vocabulary.containsLearnedWord(original) &&
                !(replacement.any(Char::isWhitespace) && data.feedback.learnedFromTyping(language, original))) return null
            if (data.feedback.prefersLiteral(language, original, replacement)) return null
        }
        val spelling = if (language == "ru") {
            data.lexicon?.predictions?.display(replacement) ?: replacement
        } else replacement.lowercase(Locale.ROOT)
        if (language == "ru" && data.cases?.allowsPublicName(spelling) == false) return null
        if (language == "ru" && !data.yo.allowsAutomaticSpelling(original, spelling)) return null
        return if (original.firstOrNull()?.isUpperCase() == true) spelling.replaceFirstChar(Char::uppercase) else spelling
    }

    fun shutdown() { boundaryWorker.shutdownNow() }
}
