// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import ru.govorun.keyboard.BackspaceEditing
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.PersonalDictionary
import ru.govorun.keyboard.suggestions.TypedBoundaryCorrection.BoundaryDecision
import ru.govorun.keyboard.ui.MAX_KEYBOARD_SUGGESTIONS

internal const val KEY_AUTO_CORRECT = "keyboard_auto_correct"
internal const val KEY_SPACE_COMPLETION = "keyboard_space_completion"

/** One queued latest request; stale spelling scans stop instead of delaying the next key. */
internal class TypedSuggestionWorker(
    private val context: Context,
    private val properNames: RussianProperNames,
    sharedProfanityFilter: () -> KeyboardProfanityFilter,
) : AutoCloseable {
    // Keep suggestions and a pending space-key decision below the editor, ahead of background learning.
    private val worker = KeyboardWorkers.single("KeyboardSuggestions", Process.THREAD_PRIORITY_BACKGROUND / 2)
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    private val profanityFilter by lazy(sharedProfanityFilter)
    private val correctionData = TypingDictionaries(context) { profanityFilter }
    val boundaryCorrection = TypedBoundaryCorrection(context, correctionData, main) { profanityFilter }
    private val contextualPrefixRanker = ContextualPrefixRanker(context, main, ::cancel)
    private val submit = Runnable { pending?.let { task -> worker.execute(task) }; pending = null }
    private var pending: Runnable? = null
    private var requestedAnchor: String? = null
    private val prefetch = NextWordPrefetch(main, contextualPrefixRanker, generation)

    fun setKeyboardVisible(visible: Boolean) = contextualPrefixRanker.setKeyboardVisible(visible)
    fun prepareNextWordOnSpaceDown() = prefetch.onSpaceDown()
    fun expectsContinuationAfter(word: String) = word.equals(requestedAnchor, ignoreCase = true)
    fun prepareAutoCorrection(language: String) = correctionData.prefetch(language)
    fun activateLanguage(language: String) { correctionData.activate(language) }

    fun cancel() {
        generation.incrementAndGet()
        main.removeCallbacks(submit)
        pending = null
        requestedAnchor = null
        prefetch.cancel()
    }
    fun request(language: String, prefix: String, textContext: KeyboardTextContext.Context, type: Int, personalize: Boolean,
        profanity: Boolean, capitals: Boolean, taps: List<List<TypedLexicon.TapOption>>,
        correctionInput: BackspaceEditing.TypedEvidence?, enableSpaceCompletion: Boolean,
        checkDictionaryWord: Boolean, readLearnedWords: Boolean, nextWordText: String?, typedAt: Long? = null,
        literalAtCaret: Boolean = false, restoringEditor: Boolean = false, manualAtCaret: Boolean = false, insideWord: Boolean = false,
        deliver: (List<String>, List<String>, String?, Boolean, Boolean, BackspaceEditing.TypedEvidence?) -> Unit) {
        val startedAt = SystemClock.uptimeMillis()
        val shortRussianPrefix = language == "ru" && !textContext.lookup && prefix.length in 1..3 &&
            prefix.all { it in 'а'..'я' || it == 'ё' }
        val restoreContext = restoringEditor && language == "ru" && !textContext.lookup &&
            textContext.contextualPrefixHistory.isNotBlank() && prefix.isRussianPredictionPrefix()
        val deadline = contextualSuggestionDeadline(startedAt, typedAt, shortRussianPrefix, prefix.length)
        cancel()
        val request = generation.get()
        val personal = if (personalize && textContext.allowsPersonalContinuations)
            PersonalDictionary.profile(context).continuations else null
        val personalGeneration = personal?.generation()
        if (personal != null && prefix.isEmpty()) requestedAnchor = textContext.personalHistory.lastOrNull()
        fun current() = generation.get() == request && personal?.generation() == personalGeneration
        if (restoreContext) contextualPrefixRanker.prepare {
            textContext.contextualPrefixHistory.takeIf { prefix.isNotEmpty() && current() }
        }
        fun withinWindow() = current() && (restoreContext || SystemClock.uptimeMillis() < deadline)
        fun calculate(suggestions: SuggestionData) {
            if (!current()) return
            val data = suggestions.correction
            val dictionary = suggestions.dictionary
            val grammarChecks = RussianSuggestionGrammar(data, language, prefix, textContext, type)
            val previousWord = grammarChecks.previousWord
            val previousPreposition = grammarChecks.previousPreposition
            val placeCases = grammarChecks.placeCases
            val lexicalId = data.lexicon?.contextId(prefix).takeIf { prefix.isNotEmpty() }
            val listedSpelling = prefix.isNotEmpty() && (
                lexicalId != null ||
                    readLearnedWords && data.vocabulary.recognizes(prefix) ||
                    personalize && PersonalDictionary.profile(context).spellings(language).contains(prefix)
                )
            val display by lazy(LazyThreadSafetyMode.NONE) { properNames.formatter(language, type) }
            if (nextWordText != null && listedSpelling && contextualPrefixRanker.hasAdditionalRanker)
                prefetch.schedule(nextWordText, type, prefix.length, request, startedAt, ::current)
            val protectName = prefix.length > 1 && prefix.first().isUpperCase() &&
                display(prefix.lowercase(Locale.ROOT)).firstOrNull()?.isUpperCase() == true
            val contextAllowsVulgar = prefix.isNotEmpty() || textContext.history.any { !profanityFilter.allows(it) }
            val hidden = KeyboardLearning.hiddenWords(context)
            fun visible(word: String) = profanityFilter.visible(word, profanity, contextAllowsVulgar)
            fun allowed(word: String) = word.lowercase(Locale.ROOT) !in hidden && visible(word)
            val namedContinuations = grammarChecks.namedContinuations
            val namePart = grammarChecks.namePart
            // Unprompted place names compete with ordinary words only in explicitly named contexts.
            fun allowedPlace(word: String) = language != "ru" || prefix.isNotEmpty() || namedContinuations || !grammarChecks.isPlace(word)
            val personalHistory = personal?.let { data.vocabulary.context(textContext.personalHistory, ::allowed) }
            val hiddenHere = if (prefix.isEmpty() && personalHistory != null)
                runCatching { personal?.hiddenAfter(personalHistory.words, personalHistory.privateWords).orEmpty() }.getOrDefault(emptySet())
            else emptySet()
            fun allowedHere(word: String) = allowed(word) && TypedLexicon.key(word) !in hiddenHere && allowedPlace(word)
            val personalNext = personal?.let { model ->
                val history = requireNotNull(personalHistory)
                fun available(word: String) = allowedHere(word) && grammarChecks.compatibleWithContext(word) &&
                    data.vocabulary.recognizes(word) && data.cases?.allowsStandalonePatronymic(word, prefix, namePart) != false
                if (prefix.isEmpty()) {
                    // A single use or a single shared word is weak evidence for an unprompted suggestion.
                    model.predictions(history.words, privateWords = history.privateWords,
                        limit = 1, minimumContextWords = history.words.size.coerceAtLeast(2),
                        minimumStrength = 2.0, allowed = ::available)
                } else {
                    model.predictions(history.words, prefix, history.privateWords, limit = 2, allowed = ::available)
                }
            }.orEmpty()
            val completions = if (textContext.lookup) dictionary.lookupCompletions(prefix, readLearnedWords) {
                visible(it)
            } else emptyList()
            val nextWords = if (language == "ru" && prefix.length <= 32 && !textContext.lookup &&
                textContext.predictionHistory.isNotEmpty()) {
                val options = TypingCompletionData.dialogue(context.assets)
                    ?.continuations(textContext.predictionHistory, textContext.opening, prefix)
                options?.copy(words = options.words.filter {
                    allowedHere(it) && (prefix.isNotEmpty() || grammarChecks.compatibleWithContext(it))
                }) ?: RussianDialoguePredictions.Continuations(emptyList(), 0)
            } else null
            val phraseCompletions = if (language == "ru" && !textContext.lookup && prefix.length >= 2 &&
                textContext.personalHistory.size >= 2 && personalNext.isEmpty() && !protectName)
                TypingCompletionData.dialogue(context.assets)?.complete(textContext.personalHistory, prefix).orEmpty()
            else emptyList()
            val prefixKey = TypedLexicon.key(prefix)
            val canRankContext = language == "ru" && data.lexicon != null && !namedContinuations &&
                !protectName && !textContext.lookup && textContext.contextualPrefixHistory.isNotBlank() &&
                prefix.isRussianPredictionPrefix()
            val cached = if (canRankContext && shortRussianPrefix && prefix.length > 1)
                contextualPrefixRanker.cachedCompletion(textContext.contextualPrefixHistory, prefixKey, placeCases)
            else emptyList()
            val nativeAhead = if (contextualPrefixRanker.available && !restoreContext && canRankContext &&
                shortRussianPrefix && !contextualPrefixRanker.hasCausalSource && personalNext.isEmpty() &&
                (previousPreposition == null || nextWords?.words.isNullOrEmpty()) && withinWindow()) {
                contextualPrefixRanker.offerAhead(textContext.contextualPrefixHistory, prefixKey, placeCases, deadline, ::withinWindow)
            } else null
            val result = if (completions.isNotEmpty()) TypedDictionary.Result(completions)
            else dictionary.suggest(prefix, readLearnedWords, textContext.history, if (language == "ru") taps else emptyList(),
                protectExactSpelling = protectName, opening = textContext.opening, personalNext = personalNext,
                nextWords = nextWords, caseHistory = textContext.personalHistory, phraseCompletions = phraseCompletions,
                namedContinuations = namedContinuations, namePart = namePart,
                placeContinuation = placeCases != 0,
                permitted = { visible(it) && TypedLexicon.key(it) !in hiddenHere && allowedPlace(it) &&
                    grammarChecks.compatiblePlace(it) && grammarChecks.agreesWithSubject(it) }) {
                generation.get() != request
            }
            val completionOffer = if (enableSpaceCompletion && language == "ru" && correctionInput != null && !textContext.lookup &&
                !listedSpelling && prefix.length >= 2 && prefix.all { it in 'а'..'я' || it == 'ё' } &&
                !namedContinuations &&
                !data.vocabulary.recognizes(prefix)) {
                val history = textContext.predictionHistory
                val afterGreeting = textContext.opening && history.size >= 2 &&
                    TypingCompletionData.isSalutation(textContext.contextualPrefixHistory.substringBeforeLast(' '))
                dictionary.confidentSpaceCompletion(prefix, history, history.size == 1 || afterGreeting) {
                    !current() || SystemClock.uptimeMillis() >= deadline
                }?.takeIf {
                    allowedHere(it) && grammarChecks.compatibleWithContext(it) && grammarChecks.compatiblePlace(it) && !profanityFilter.demoted(it, prefix)
                }
            } else null
            val shortCompletion = completionOffer.takeIf { prefix.length <= 3 }
            val spaceCompletion = completionOffer.takeIf { prefix.length >= 4 }
            val countPromotion = if (canRankContext && prefix.length <= 1 && !capitals &&
                prefix.all { it in 'а'..'я' || it == 'ё' } && result.personalSpellings.isEmpty() &&
                personalNext.isEmpty() && withinWindow()) {
                TypingCompletionData.readyContextRanker()?.preparePromotion(textContext.predictionHistory, prefixKey)
            } else null
            val hasCompletions = hasCompetingCompletions(prefix, result.words)
            val measuredShort = language == "ru" && prefix.length in 2..3 &&
                correctionInput?.taps?.size == prefix.length && correctionInput.taps.all { it.isNotEmpty() }
            val pendingBoundary = correctionInput?.let { boundaryCorrection.pendingDecision(language, it, personalize, profanity) }
            fun publish(decision: BoundaryDecision?, correction: CorrectionData? = correctionData.ready(language)) {
                if (!current()) return
                val completing = spaceCompletion != null && decision?.replacement == null && decision?.otherReading == null
                val automatic = if (completing) spaceCompletion else decision?.replacement
                val replacement = automatic ?: decision?.suggestion
                val keepPlaces = placeCases != 0 || !prefersOrdinaryCompletions(prefix, namedContinuations)
                val governedCompletion = result.caseCompletion.takeIf { result.caseCompletionIsGoverned }
                val minimumAlternative = if (language == "ru" && !textContext.lookup && prefix.length >= 2 && '-' !in prefix) {
                    lexicalId?.let { data.lexicon?.minimumAlternativeFrequency(it) } ?: 0
                } else 0
                // A rare dictionary match cannot displace an otherwise complete common word.
                fun plausibleContinuation(word: String) = minimumAlternative == 0 || word == governedCompletion ||
                    word in result.agreedNames || word in result.personalSpellings || word.equals(prefix, ignoreCase = true) ||
                    word.startsWith(prefix, ignoreCase = true) &&
                    data.lexicon?.hasAlternativeFrequency(word, minimumAlternative) == true
                fun deferred(word: String) = language == "ru" && prefix.isNotEmpty() &&
                    word != governedCompletion && word !in result.agreedNames &&
                    result.personalSpellings.none { it.equals(word, ignoreCase = true) } &&
                    (if (namePart == null)
                        deferRussianName(word, prefix, data.lexicon, keepPlaces) { data.cases?.isPlaceOnly(it) == true }
                    else data.cases?.matchesNamePart(word, namePart) != true)
                fun rejected(word: String) = personalize && prefix.length >= 2 &&
                    data.feedback.prefersLiteral(language, prefix, word)
                // Reopening an editor gives us text without a tap history. It can supply
                // choices to the strip, never evidence for a replacement on Space.
                val manualFromText = manualAtCaret && !insideWord && language == "ru" && !listedSpelling &&
                    prefix.length in RussianTapCandidates.MIN..RussianTapCandidates.MAX
                val shorterOnly = manualFromText && result.words.singleOrNull()?.let { it.length < prefix.length } == true
                val needsCorrectionAlternatives = (correctionInput != null || manualFromText) &&
                    replacement == null && completions.isEmpty() && !protectName &&
                    (shorterOnly || result.words.all { it.equals(prefix, ignoreCase = true) })
                val checkPair = manualAtCaret && language == "ru" && !listedSpelling && !protectName &&
                    prefix.length in 4..20 && completions.isEmpty() &&
                    result.personalSpellings.isEmpty() && !hasCompetingCompletions(prefix, result.words)
                if ((needsCorrectionAlternatives || checkPair) && correction == null) {
                    correctionData.afterPrefetch(language) { ready ->
                        main.post { if (current()) worker.execute { publish(decision, ready) } }
                    }
                    return
                }
                val extra = when {
                    needsCorrectionAlternatives -> correction?.ranker?.manualAlternatives(prefix, taps, shorterOnly) {
                        generation.get() != request
                    }.orEmpty().map { it.word }
                    language == "ru" && prefix.length >= 7 && !listedSpelling && !protectName && completions.isEmpty() &&
                        (manualFromText || correctionInput != null) && result.words.size <= 1 -> {
                        val stem = replacement ?: result.words.singleOrNull()
                        if (stem != null && result.words.all { it.equals(stem, ignoreCase = true) })
                            listOfNotNull(correction?.ranker?.correctedEnding(prefix, stem))
                        else null
                    }
                    else -> null
                }?.filter { allowed(it) && data.lexicon?.predictions?.allows(it) != false }?.take(2).orEmpty()
                fun allowedPair(phrase: String) = allowed(phrase) && data.lexicon?.predictions?.allows(phrase) != false &&
                    phrase.split(' ').all { allowedHere(it) && !profanityFilter.demoted(it, prefix) } &&
                    data.cases?.incompatibleAfterPreposition(phrase.substringBefore(' '),
                        phrase.substringAfter(' '), allGovernedCases = true) != true
                val pairs = if (checkPair) correction?.ranker?.manualBoundaries(
                    prefix, textContext.history, data.cases, TypingCompletionData.readyContextRanker()?.counts,
                    replacement, ::allowedPair, expired = { !current() }
                ) else null
                val alternatives = pairs?.alternate?.let { extra + it } ?: extra
                val options = listOfNotNull(pairs?.exact) + result.words + alternatives
                val readings = if (checkPair && !namedContinuations && !textContext.lookup)
                    correction?.ranker?.stripReadings(prefix, taps.ifEmpty { correctionInput?.taps.orEmpty() },
                        options, replacement, textContext.history, checkDictionaryWord) { !current() } ?: options
                else options
                val allowed = grammarChecks.orderedForms(readings.filter {
                    visible(it) && !rejected(it) && (listedSpelling || it != prefix) && grammarChecks.compatibleWithContext(it) &&
                        plausibleContinuation(it) && (it in result.personalSpellings || it in result.agreedNames || it == prefix ||
                        if (namePart != null) data.cases?.allowsRequestedPublicName(it, namePart) == true
                        else data.cases?.allowsOrdinaryTypedName(it, prefix, preferKnownPeople = namedContinuations) != false)
                }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .sortedBy { profanityFilter.demoted(it, prefix) })
                fun permittedReading(text: String?) = text?.lowercase(Locale.ROOT)?.takeIf {
                    !KeyboardLearning.ignored(context, it) &&
                        visible(it) && !profanityFilter.demoted(it, prefix) && !rejected(it) &&
                        data.lexicon?.hasAlternativeFrequency(it, minimumAlternative) != false
                }
                val permitted = permittedReading(replacement)
                val other = permittedReading(decision?.otherReading)?.takeIf(::allowedHere)
                val shortOffer = replacement?.takeIf {
                    measuredShort && permitted != null && decision?.suggestion == it &&
                        (hasCompletions || automatic == null) && !it.equals(prefix, ignoreCase = true)
                }
                val planned = permitted.takeIf { shortOffer == null }
                val alternative = result.recommendation?.takeIf {
                    it in allowed && !profanityFilter.demoted(it, prefix) && !rejected(it)
                }
                val literalVisible = allowed.any { it.equals(prefix, ignoreCase = true) }
                val showLiteral = listedSpelling && !KeyboardLearning.ignored(context, prefix) && visible(prefix)
                val completion = result.caseCompletion?.takeIf {
                    it == allowed.firstOrNull() && !profanityFilter.demoted(it, prefix) && !rejected(it)
                }
                val first = completion ?: replacement?.takeIf { planned != null && it != prefix && it.equals(prefix, ignoreCase = true) }
                val leading = when {
                    other != null -> listOfNotNull(planned, other)
                    planned != null && ' ' in planned -> listOfNotNull(planned, prefix.takeIf { showLiteral })
                    first != null -> listOfNotNull(first, prefix.takeIf { showLiteral }, planned)
                    planned != null -> listOfNotNull(prefix.takeIf { showLiteral }, planned)
                    alternative != null && !literalVisible && showLiteral -> listOf(prefix, alternative)
                    else -> emptyList()
                }
                val lexicon = data.lexicon
                val variant = if (language == "ru" && lexicon != null) lexicon.yoAlternative(prefix) {
                    allowed(it) && lexicon.predictions.allows(it) && !rejected(it) &&
                        (it in result.agreedNames || data.cases?.allowsOrdinaryTypedName(it, prefix) != false)
                } else null
                val candidates = (leading + allowed)
                    .withYoAlternative(variant, prioritize = variant == null || !deferred(variant))
                val ordered = if (language == "ru" && prefix.isNotEmpty()) {
                    val (names, other) = candidates.partition(::deferred)
                    other + names
                } else candidates
                val salutationNames = if (language == "ru" && !textContext.lookup && textContext.opening &&
                    prefix.isNotEmpty() && prefix.all { it.lowercaseChar() in 'а'..'я' || it.lowercaseChar() == 'ё' }) {
                    TypingCompletionData.salutationNames(context.assets, textContext.contextualPrefixHistory, prefix) {
                        data.cases?.matchesNamePart(it, RussianCaseCompletions.NamePart.GIVEN) == true &&
                            allowedHere(it) && !rejected(it) && !profanityFilter.demoted(it, prefix)
                    }
                } else emptyList()
                val rankedWords = if (salutationNames.isEmpty()) ordered.distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
                else (leading + salutationNames + ordered).distinctBy(TypedLexicon::key).take(MAX_KEYBOARD_SUGGESTIONS)
                val exact = if (personalize && !textContext.lookup && prefix.length >= 2)
                    PersonalSpellings.completions(PersonalDictionary.profile(context).spellings(language), prefix) { word ->
                        allowed(word) && data.cases?.allowsStandalonePatronymic(word, prefix, namePart) != false
                    }
                else emptyList()
                // On the suggestion worker, after ordinary and personal candidates. Never
                // rank a phrase over an existing answer or wait for another model to load.
                val words = if (checkPair && prefix.length >= 7 && !insideWord && !textContext.lookup &&
                    replacement == null && rankedWords.isEmpty() && exact.isEmpty()) {
                    val phrase = correction?.ranker?.manualEmptyStripSplit(prefix, TypingCompletionData.readyContextRanker()?.counts,
                        data.cases) { !current() }
                    if (phrase != null && allowedPair(phrase) && !rejected(phrase) &&
                        grammarChecks.compatibleWithContext(phrase)) listOf(phrase) else rankedWords
                } else rankedWords
                val formatted = formatTypedSuggestions(words, planned, replacement, prefix, capitals, salutationNames,
                    result.personalSpellings, data.cases, textContext.history.lastOrNull()) { display(it) }
                val combined = if (exact.isEmpty()) null else (exact + formatted).zip(exact + words)
                    .distinctBy { it.first }.take(MAX_KEYBOARD_SUGGESTIONS)
                val unknownWord = checkDictionaryWord && isUnlistedWord(context.assets, language, prefix, minimumLength = 2)
                fun agreeWithFirst(shown: List<String>) = shortCompletion?.takeIf {
                    automatic == null && shown.firstOrNull() == it && !rejected(it)
                }
                val grammar = data.cases.takeIf { prefix.isNotEmpty() && !textContext.lookup &&
                    !namedContinuations && result.personalSpellings.isEmpty() && exact.isEmpty() }
                val modifier = previousWord?.let { grammar?.singleModifierCase(it) } ?: 0
                fun compatibleModifier(word: String) =
                    modifier == 0 || grammar?.compatibleModifier(word, modifier) != false
                fun eligible(word: String) = word.length > prefix.length && TypedLexicon.key(word).startsWith(prefixKey) &&
                    allowedHere(word) && grammarChecks.compatibleWithContext(word) && grammarChecks.compatiblePlace(word) &&
                    data.cases?.allowsOrdinaryTypedName(word, prefix) != false &&
                    !deferred(word) && !rejected(word) && !profanityFilter.demoted(word, prefix) &&
                    plausibleContinuation(word)
                val contextRanker = if (lexicon != null && language == "ru" && prefix.length in 1..3 &&
                    prefix.all { it in 'а'..'я' || it == 'ё' } && !capitals &&
                    !textContext.lookup && !namedContinuations && !protectName && salutationNames.isEmpty() &&
                    combined == null && result.personalSpellings.isEmpty() && personalNext.isEmpty() &&
                    planned == null && first == null && shortCompletion == null) {
                    TypingCompletionData.readyContextRanker()?.prepare(textContext.predictionHistory, prefixKey) { word ->
                        lexicon.predictions.allows(word) && eligible(word) && compatibleModifier(word)
                    }
                } else null
                val side = if (language == "ru" && hasCompletions && correctionInput != null && !listedSpelling &&
                    !protectName && !insideWord && !namedContinuations && !textContext.lookup && !capitals &&
                    planned == null && combined == null && result.personalSpellings.isEmpty() && prefix == prefixKey)
                    correction?.ranker?.prefixReading(prefixKey, textContext.predictionHistory, result.words, pendingBoundary?.decision?.replacement,
                        result.recommendation, TypingCompletionData.readyContextRanker()?.counts)?.takeIf {
                        permittedReading(it) != null && allowedHere(it) && grammarChecks.compatibleWithContext(it) && !deferred(it)
                    } else null
                fun finish(shown: List<String>, raw: List<String>, recommendation: String?,
                    evidence: BackspaceEditing.TypedEvidence?, native: List<String> = emptyList(), contextual: List<String> = emptyList()) {
                    val order = if (modifier != 0 && recommendation == null)
                        grammar?.agreementOrder(shown, prefixKey, modifier) else null
                    val displayed = order?.map(shown::get) ?: shown
                    val spellings = order?.map(raw::get) ?: raw
                    val ranked = if (recommendation == null)
                        contextRanker?.rank(displayed, spellings, ::compatibleModifier) else null
                    val accepted = ranked?.first ?: displayed
                    val acceptedRaw = ranked?.second ?: spellings
                    val fused = if (recommendation == null) {
                        val literal = prefix.takeIf { literalAtCaret && modifier == 0 }
                        contextRanker?.fuse(accepted, acceptedRaw, native, literal, ::compatibleModifier)
                    } else null
                    val finalWords = fused?.first ?: accepted
                    val finalRaw = fused?.second ?: acceptedRaw
                    val refined = if (modifier == 0 && recommendation == null) contextRanker?.refineTyped(
                        prefix, finalWords, finalRaw, native, literalAtCaret, unknownWord,
                    ) { lexicon?.predictions?.allows(it) == true && eligible(it) } else null
                    val caseOrder = if (modifier != 0 && recommendation == null)
                        grammar?.demoteModifierConflicts(finalWords, prefixKey, modifier) else null
                    val displayedWords = refined?.first ?: caseOrder?.map(finalWords::get) ?: finalWords
                    val rawWords = refined?.second ?: caseOrder?.map(finalRaw::get) ?: finalRaw
                    val promoted = if (recommendation == null && planned == null && modifier == 0 &&
                        combined == null && salutationNames.isEmpty()) {
                        countPromotion?.choose(displayedWords, rawWords, contextual) { word ->
                            lexicon?.predictions?.allows(word) == true && eligible(word)
                        }
                    } else null
                    val panel = grammarChecks.trimAfterCompletedNoun(promoted ?: (displayedWords to rawWords),
                        preserveAlternatives = recommendation != null || combined != null || result.personalSpellings.isNotEmpty())
                    if (shortOffer != null && recommendation == null) {
                        val auto = automatic != null
                        val merged = offerShortNeighbor(panel, shortOffer, auto)
                        deliver(merged.first, merged.second, shortOffer.takeIf { auto }, unknownWord, listedSpelling, null)
                    } else {
                        val row = retainPrefixReading(panel, prefix, side.takeIf { recommendation == null }, unknownWord)
                        deliver(row.first, row.second, recommendation, unknownWord, listedSpelling, evidence)
                    }
                }
                fun publishDictionary() {
                    if (!current()) return
                    val shown = combined?.map { it.first } ?: formatted
                    val confirmed = agreeWithFirst(shown)
                    finish(shown, combined?.map { it.second } ?: words, automatic?.takeIf { planned != null } ?: confirmed,
                        correctionInput.takeIf { completing || confirmed != null })
                }
                val tentativeCompletion = first?.takeIf {
                    it == completion && !result.caseCompletionIsGoverned && it.length > prefix.length &&
                        TypedLexicon.key(it).startsWith(prefixKey)
                }
                val attestedContinuation = previousPreposition != null && result.hasAttestedNextWords
                val reuseContext = shortRussianPrefix && !restoreContext &&
                    contextualPrefixRanker.shouldReuseSecondLetter(prefixKey, deadline)
                if (!contextualPrefixRanker.available || (!withinWindow() && !reuseContext) || !canRankContext || lexicon == null ||
                    attestedContinuation && !contextualPrefixRanker.hasCausalSource ||
                    salutationNames.isNotEmpty() || combined != null ||
                    prefix.isNotEmpty() && result.personalSpellings.isNotEmpty() ||
                    (first != null && tentativeCompletion == null) || planned != null) {
                    nativeAhead?.second?.cancel(false)
                    main.post(::publishDictionary)
                    return
                }
                fun allowedRanked(predicted: List<String>) = grammarChecks.orderedForms(eligibleContextualWords(predicted, lexicon, ::eligible))
                val prepared = contextualPrefixRanker.preparedFallback(
                    textContext.contextualPrefixHistory, prefixKey, cached, nativeAhead, reuseContext, shortRussianPrefix && !restoreContext,
                )
                fun publishRanked(allowedPredictions: List<String>, native: List<String>) {
                    if (allowedPredictions.isEmpty()) {
                        publishDictionary()
                        return
                    }
                    val contextual = if (tentativeCompletion == null) allowedPredictions.take(3)
                    else listOf(allowedPredictions.first(), tentativeCompletion) + allowedPredictions.drop(1).take(2)
                    val personalWord = if (prefix.isEmpty()) ordered.firstOrNull { it in result.personalSpellings } else null
                    val general = grammarChecks.orderedPlaces(
                        (contextual + ordered.filter { it != personalWord }).distinctBy(TypedLexicon::key),
                    )
                    val chosen = if (personalWord == null) general.take(MAX_KEYBOARD_SUGGESTIONS) else {
                        val personal = personalNext.map { it.copy(word = personalWord) }
                        PersonalContinuations.withPublicWords(general, personal,
                            minimumPublicLead = 2).take(MAX_KEYBOARD_SUGGESTIONS)
                    }
                    val shown = chosen.map { word ->
                        when {
                            capitals -> word.uppercase(Locale.ROOT)
                            prefix.firstOrNull()?.isUpperCase() == true -> display(word).replaceFirstChar(Char::uppercase)
                            else -> display(word)
                        }
                    }
                    val confirmed = agreeWithFirst(shown)
                    finish(shown, chosen, confirmed, correctionInput.takeIf { confirmed != null }, native,
                        contextual = allowedPredictions)
                }
                val delivery = TypedContextDelivery(main, prepared, reuseContext, attestedContinuation,
                    contextRanker != null, ::current, ::allowedRanked, ::publishRanked)
                if (reuseContext && !withinWindow()) {
                    nativeAhead?.second?.cancel(false)
                    main.post(delivery.fallback)
                    return
                }
                // A returning editor has no keystroke deadline. Publish its contextual row once it is ready.
                if (!restoreContext) main.postAtTime(delivery.fallback, deadline)
                if (!current()) return
                if (nativeAhead != null) {
                    nativeAhead.first.thenAccept(delivery::rememberFallback)
                    nativeAhead.second.thenAccept(delivery::publishContext)
                } else {
                    contextualPrefixRanker.offer(
                        textContext.contextualPrefixHistory, prefixKey, placeCases,
                        nextWords?.words.orEmpty(), nextWords?.contextWords ?: 0,
                        deadline = deadline.takeUnless { restoreContext }, prepareRestoredHistory = restoreContext,
                        current = ::withinWindow,
                        fallbackReady = delivery::rememberFallback, ranked = delivery::publishContext)
                }
            }
            val decision = pendingBoundary?.decision
            val awaitReading = pendingBoundary != null && decision == null && hasCompletions && language == "ru" &&
                data.awaitPrefixReading(prefix, lexicalId, result, listedSpelling)
            fun publishBoundary(candidate: BoundaryDecision?) = publish(candidate.takeIf {
                it?.otherReading != null || permitsBoundaryWithCompletions(language, prefix, hasCompletions, it?.replacement,
                    it?.suggestion.takeIf { measuredShort })
            })
            if (pendingBoundary == null || decision != null || hasCompletions && !measuredShort && !awaitReading) {
                publishBoundary(decision)
            } else pendingBoundary.completion.thenAccept { ready ->
                main.post { if (current()) worker.execute { publishBoundary(ready) } }
            }
        }
        pending = Runnable {
            if (!current()) return@Runnable
            correctionData.suggestWhenReady(language, ::calculate) { ready ->
                main.post { if (current()) worker.execute { calculate(ready) } }
            }
        }
        main.post(submit)
    }

    override fun close() {
        cancel()
        boundaryCorrection.discardBoundary()
        worker.shutdownNow()
        boundaryCorrection.shutdown()
        contextualPrefixRanker.close()
        correctionData.close()
    }
}
