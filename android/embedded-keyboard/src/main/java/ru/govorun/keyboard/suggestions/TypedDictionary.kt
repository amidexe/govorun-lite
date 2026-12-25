// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import java.util.Locale
import ru.govorun.keyboard.PersonalDictionary
import ru.govorun.keyboard.ui.MAX_KEYBOARD_SUGGESTIONS

/** Typed-word search does not construct or wait for the gesture decoder. */
internal class TypedDictionary(
    private val context: Context,
    language: String,
    private val lexicon: TypedLexicon?,
    private val contextModel: RussianWordContext?,
    private val conversation: RussianWordContext?,
    private val hyphens: RussianHyphens? = null,
    preparedCaseForms: RussianCaseCompletions? = null,
) {
    private val profile = PersonalDictionary.profile(context)
    private val vocabulary = profile.vocabulary(language)
    private val memory = vocabulary.words
    private val russian = language == "ru"
    private val caseForms by lazy { preparedCaseForms ?: if (russian) TypingCompletionData.cases(context.assets) else null }

    data class Result(
        val words: List<String>,
        val recommendation: String? = null,
        val personalSpellings: Set<String> = emptySet(),
        val caseCompletion: String? = null,
        val caseCompletionIsGoverned: Boolean = false,
        val hasAttestedNextWords: Boolean = false,
        val agreedNames: Set<String> = emptySet(),
    )

    fun confidentSpaceCompletion(prefix: String, history: List<String>, oneWordContext: Boolean,
        expired: () -> Boolean): String? {
        val dictionary = lexicon ?: return null
        val last = history.lastOrNull()?.let(dictionary::contextId) ?: return null
        val prior = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        val short = prefix.length <= 3
        val folded = TypedLexicon.key(prefix)
        val models = listOfNotNull(contextModel, conversation)
        val observations = HashMap<String, Long>()
        fun collect(first: Int, second: Int?): Boolean = models.all { model ->
            model.visitFollowing(first, second, minimum = 1, expired = expired) { id, count ->
                val word = dictionary.word(id)
                if (TypedLexicon.key(word).startsWith(folded)) {
                    observations[word] = (observations[word] ?: 0) + count
                }
            }
        }

        if (!oneWordContext && prior != null && !collect(prior, last)) return null
        // Back off only when the two-word context provides no evidence for a short prefix.
        val usedOneWord = oneWordContext || short && observations.isEmpty()
        if (usedOneWord && !collect(last, null)) return null
        val best = observations.maxByOrNull { it.value }
        // Short prefixes need agreement with the ranked row and a stronger corpus lead.
        val minimum = if (short || usedOneWord) 96 else 32
        val share = if (short) 19 else 18
        val word = if (best != null && best.value >= minimum && 20 * best.value >= share * observations.values.sum()) {
            best.key
        } else {
            if (short || usedOneWord || expired()) return null
            val candidate = dictionary.phraseCompletion(prefix, history, TypingCompletionData.readyContextRanker()?.counts)
                ?: return null
            if (expired() || best != null && best.key != candidate) return null
            candidate
        }
        if (word.length - prefix.length !in 1..7 || word.any { !it.isLowerCase() } ||
            caseForms?.matchesNamePart(word, RussianCaseCompletions.NamePart.ANY) == true ||
            !dictionary.predictions.allows(word)) return null
        return dictionary.predictions.display(word).takeIf { it.startsWith(prefix) }
    }

    fun lookupCompletions(prefix: String, personalize: Boolean, permitted: (String) -> Boolean): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val blocked = KeyboardLearning.hiddenWords(context)
        val userAllows: (String) -> Boolean = { it.lowercase(Locale.ROOT) !in blocked && permitted(it) }
        val allowed: (String) -> Boolean = { userAllows(it) && lexicon?.predictions?.allows(it) != false }
        val compounds = hyphens?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS, allowed).orEmpty()
        if (russian && '–' in prefix) return compounds
        val exact = lexicon?.displayCase(prefix)?.takeIf(allowed)
        val defer = namePriority(prefix, keepPlaces = true)
        val direct = prefixCompletions(prefix, allowed, keepPlaces = true)
        val ranked = listOfNotNull(exact) + personalCompletions(prefix, personalize, userAllows).map { personalCase(it, null) } +
            orderCompoundCompletions(prefix, direct, compounds)
        return (if (defer == null) ranked else ranked.sortedBy(defer))
            .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
    }

    private fun prefixCompletions(prefix: String, allowed: (String) -> Boolean, keepPlaces: Boolean,
        rankNames: Boolean = russian, namePart: RussianCaseCompletions.NamePart? = null): List<String> {
        val defer: ((String, Int) -> Boolean)? = when {
            namePart != null -> { _, id -> caseForms?.matchesNamePart(id, namePart) != true }
            !rankNames -> null
            else -> { word, id ->
                hasNameCase(word) && !word.equals(prefix, ignoreCase = true) &&
                    (!keepPlaces || caseForms?.isPlaceOnly(id) != true)
            }
        }
        val words = lexicon?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS, allowed, defer).orEmpty()
        return hyphens?.rankCompletions(prefix, words, MAX_KEYBOARD_SUGGESTIONS, allowed) ?: words
    }

    private fun namePriority(prefix: String, keepPlaces: Boolean): ((String) -> Boolean)? {
        if (!russian) return null
        val cached = HashMap<String, Boolean>()
        return { word ->
            cached.getOrPut(word) { deferRussianName(word, prefix, lexicon, keepPlaces) { caseForms?.isPlaceOnly(it) == true } }
        }
    }

    private fun orderCompoundCompletions(prefix: String, direct: List<String>, compounds: List<String>): List<String> {
        if (compounds.isEmpty()) return direct
        // A completion that inserts a hyphen inside the typed prefix is a fallback.
        return if ('-' !in prefix && direct.any { it.length > prefix.length }) direct + compounds else compounds + direct
    }

    private fun personalCompletions(prefix: String, personalize: Boolean, allowed: (String) -> Boolean): List<String> {
        if (prefix.length < 2 || !personalize || !memory.available()) return emptyList()
        val confirmed = vocabulary.completion(prefix, allowed)
        val recent = if (confirmed == null && russian) profile.feedback.recentRussianCompletion(prefix) {
            lexicon != null && lexicon.id(it) == null && allowed(it)
        } else null
        return listOfNotNull(confirmed ?: recent)
    }

    private fun personalCase(word: String, previous: String?): String {
        if (russian && word.any(Char::isUpperCase) && profile.feedback.learnedFromTyping("ru", word)) {
            val lowercase = word.lowercase(Locale.ROOT)
            return caseForms?.capitalizedName(lowercase, previous) ?: lowercase
        }
        if (word.length < 2 || !word.first().isUpperCase() || word.drop(1).any { !it.isLowerCase() }) return word
        val lowercase = word.replaceFirstChar(Char::lowercase)
        if (!russian) return lexicon?.displayCase(lowercase) ?: lowercase
        val grammar = caseForms
        grammar?.capitalizedName(lowercase, previous)?.let { return it }
        return if (previous != null && lexicon?.id(lowercase) == null &&
            grammar?.canIntroduceUnlistedPersonalName(previous) == true) word else lowercase
    }

    fun suggest(prefix: String, personalize: Boolean, history: List<String>,
        taps: List<List<TypedLexicon.TapOption>> = emptyList(),
        protectExactSpelling: Boolean = false,
        opening: Boolean = false,
        personalNext: List<PersonalContinuations.Prediction> = emptyList(),
        nextWords: RussianDialoguePredictions.Continuations? = null,
        caseHistory: List<String> = history,
        phraseCompletions: List<String> = emptyList(),
        namedContinuations: Boolean = false,
        namePart: RussianCaseCompletions.NamePart? = null,
        placeContinuation: Boolean = false,
        permitted: (String) -> Boolean,
        cancelled: () -> Boolean = { false }): Result {
        val key = TypedLexicon.key(prefix)
        val blocked = KeyboardLearning.hiddenWords(context)
        val userAllows: (String) -> Boolean = { it.lowercase(Locale.ROOT) !in blocked && permitted(it) }
        fun allowedSpelling(word: String) = userAllows(word) && lexicon?.predictions?.allows(word) != false
        val allowed: (String) -> Boolean = { word ->
            allowedSpelling(word) &&
                (word == prefix || if (namePart != null) {
                    caseForms?.allowsRequestedPublicName(word, namePart) == true
                } else caseForms?.allowsOrdinaryTypedName(word, prefix, preferKnownPeople = namedContinuations) != false)
        }
        if (russian && '–' in prefix) {
            return Result(hyphens?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS, allowed).orEmpty())
        }
        val broadPrefix = russian && key.length in 1..2 && !namedContinuations
        val keepPlaces = placeContinuation || !prefersOrdinaryCompletions(prefix, namedContinuations)
        fun requestedName(word: String) = namePart != null && caseForms?.matchesNamePart(word, namePart) == true
        val defer: ((String) -> Boolean)? = if (namePart == null) namePriority(prefix, keepPlaces)
            else { word -> !requestedName(word) }
        val nameCases = if (broadPrefix || prefix.isEmpty() && nextWords != null && !namedContinuations)
            HashMap<String, Boolean>() else null
        // Some names also have a lowercase row and are capitalized when published.
        fun publicName(word: String) = hasNameCase(word) || nameCases?.getOrPut(word) {
            lexicon?.displayCase(word)?.let(::hasNameCase) == true
        } == true
        fun allowedContext(word: String) = allowed(word) && (!broadPrefix || !publicName(word))
        fun allowedPersonal(word: String) = userAllows(word) &&
            caseForms?.allowsStandalonePatronymic(word, prefix, namePart) != false
        val previous = caseHistory.lastOrNull()
        val learned = personalCompletions(prefix, personalize, ::allowedPersonal).map { personalCase(it, previous) }
        val continuations = personalNext.filter { allowedPersonal(it.word) }.map { prediction ->
            val word = personalCase(prediction.word, previous)
            if (word == prediction.word) prediction else prediction.copy(word = word)
        }
        val personal = (continuations.map { it.word } + learned).distinctBy(TypedLexicon::key)
            .let { if (prefix.isEmpty()) it else it.take(1) }
        val spellings = personal.toSet()
        val continued = if (prefix.isEmpty()) emptyList() else nextWords?.words.orEmpty().filter(::allowedContext)
        fun display(word: String) = when {
            word in spellings -> word
            requestedName(word) -> word.replaceFirstChar(Char::uppercase)
            else -> lexicon?.predictions?.display(word) ?: word
        }
        fun completions(general: List<String>, leading: List<String> = emptyList()): List<String> {
            val ranked = (leading.filter { allowed(it) || it in spellings && userAllows(it) } +
                personal.filter(userAllows) + general.filter(allowed)).map(::display)
            val ordered = if (defer == null) ranked else ranked.sortedBy {
                it !in spellings && defer(it)
            }
            return ordered.distinctBy(TypedLexicon::key).take(MAX_KEYBOARD_SUGGESTIONS)
        }
        if (prefix.isEmpty() && nextWords != null) {
            fun allowedPublic(word: String) = allowed(word) && (namedContinuations || !publicName(word))
            val public = nextWords.words.filter(::allowedPublic)
            val ranked = if (defer == null) public else public.sortedBy(defer)
            val words = ranked.filter(userAllows).distinctBy(TypedLexicon::key).toMutableList()
            if (words.size < 3 && history.isNotEmpty() && !cancelled()) {
                val general = contextModel?.rankedContinuations(history, conversation) ?: emptySequence()
                val dialogue = TypingCompletionData.dialogue(context.assets)
                val alternatives = sequence {
                    yieldAll(general)
                    if (history.size > 1) yieldAll(dialogue?.after(history.takeLast(1), false).orEmpty())
                    val pronoun = caseForms?.continuationPronoun(caseHistory)
                    if (pronoun != null)
                        yieldAll(dialogue?.after(history.dropLast(1) + pronoun, opening).orEmpty())
                }
                val seen = words.mapTo(mutableSetOf(), TypedLexicon::key)
                for (word in alternatives) {
                    if (cancelled()) break
                    if (allowedPublic(word) && seen.add(TypedLexicon.key(word))) words.add(word)
                    if (words.size >= 3) break
                }
            }
            return Result(PersonalContinuations.withPublicWords(words, continuations, minimumPublicLead = 2)
                .take(MAX_KEYBOARD_SUGGESTIONS).map(::display),
                personalSpellings = spellings,
                hasAttestedNextWords = nextWords.contextWords >= 2 && public.size >= 3)
        }
        // A single letter is weak evidence for a name. With two letters keep direct matches,
        // but let ordinary words lead instead of promoting names from generic corpus context.
        val suppressNames = broadPrefix && key.length == 1
        val direct = prefixCompletions(prefix, if (suppressNames) ::allowedContext else allowed,
            keepPlaces = keepPlaces, rankNames = russian && !suppressNames, namePart = namePart)
        val base = if (broadPrefix && key.length == 2) direct.sortedBy(::publicName) else direct
        val exactId = lexicon?.id(prefix)
        val exact = lexicon?.displayCase(prefix) ?: prefix.takeIf { protectExactSpelling }
        val repairedSpelling = (hyphens?.correction(prefix, adjacentTap = true)
            ?: if (russian && exact == null) lexicon?.let { it.restoredInfinitiveId(prefix)?.let(it::word) } else null)?.takeIf(allowed)
        val compounds = listOfNotNull(repairedSpelling) + hyphens?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS, allowed).orEmpty()
        if (compounds.isNotEmpty()) {
            val correction = repairedSpelling?.takeIf { exact == null && learned.isEmpty() }
            val candidates = if (repairedSpelling == null) orderCompoundCompletions(prefix, base, compounds) else compounds + base
            val words = completions(listOfNotNull(exact, correction) + continued + candidates)
            return Result(words, correction, spellings)
        }
        if (russian && prefix.length >= 2 && caseHistory.isNotEmpty()) {
            val grammar = caseForms
            val publicContinuation = prefix.length <= 5 && phraseCompletions.any {
                !hasNameCase(it) && allowedContext(it)
            }
            val nameForms = if (publicContinuation) emptyList() else
                grammar?.agreeingNamePart(prefix, caseHistory, if (namePart == null) ::allowedSpelling else allowed,
                    cancelled).orEmpty()
            if (nameForms.isNotEmpty()) {
                val literal = exact?.takeUnless(::hasNameCase)
                val agreed = nameForms.map(RussianNameForms.Completion::word)
                val otherCases = nameForms.flatMap(RussianNameForms.Completion::otherCases).toSet()
                val fallback = completions(base).filterNot { word ->
                    hasNameCase(word) && word !in spellings && !word.equals(prefix, ignoreCase = true) &&
                        TypedLexicon.key(word) in otherCases
                }
                val words = (listOfNotNull(literal) + agreed + fallback)
                    .distinctBy(TypedLexicon::key).take(MAX_KEYBOARD_SUGGESTIONS)
                val leader = agreed.first().takeIf { literal == null }
                return Result(words, personalSpellings = spellings, caseCompletion = leader,
                    caseCompletionIsGoverned = leader != null, agreedNames = agreed.toSet())
            }
            val minimumAlternative = exactId?.let { lexicon.minimumAlternativeFrequency(it) } ?: 0
            val governed = grammar?.governedForm(prefix, caseHistory, onCommit = false)?.takeIf {
                allowed(it) && lexicon?.hasAlternativeFrequency(it, minimumAlternative) != false
            }
            val grammatical = grammar?.complete(caseHistory, prefix, personal, ::allowedContext, allowed, cancelled)
            val matching = grammatical?.words.orEmpty()
            val givenName = grammatical?.givenName
            if (givenName != null && governed == null && personal.isEmpty()) {
                val words = (listOf(givenName) + completions(base, listOfNotNull(exact) + matching + continued))
                    .distinctBy(TypedLexicon::key).take(MAX_KEYBOARD_SUGGESTIONS)
                return Result(words, personalSpellings = spellings, caseCompletion = givenName,
                    caseCompletionIsGoverned = true)
            }
            val keepSubject = governed != null && grammar?.permitsNominativeSubject(caseHistory) == true
            val preferredForms = when {
                governed == null -> emptyList()
                keepSubject -> listOfNotNull(exact, governed)
                else -> listOfNotNull(governed, exact)
            }
            val forms = preferredForms + matching
            val attested = if (governed == null && (exactId == null || grammar?.keepsLiteral(exactId, caseHistory) != true))
                phraseCompletions.filter(::allowedContext) else emptyList()
            if (forms.isNotEmpty() || attested.isNotEmpty()) {
                val localOnly = personal.firstOrNull { grammar?.unclassified(it) == true && allowed(it) }
                val words = completions(listOfNotNull(exact) + base,
                    listOfNotNull(localOnly) + attested + preferredForms + continued + matching)
                val leader = attested.firstOrNull() ?: forms.first()
                val extendsPrefix = (key.length >= 3 || attested.isNotEmpty()) && leader.length > prefix.length &&
                    personal.none { it.equals(prefix, ignoreCase = true) } &&
                    (exactId == null || grammar?.keepsLiteral(exactId, caseHistory) != true)
                val completion = leader.takeIf { it == words.firstOrNull() && (it == governed || extendsPrefix) }
                return Result(
                    words, personalSpellings = spellings, caseCompletion = completion,
                    caseCompletionIsGoverned = completion != null && completion == governed,
                )
            }
        }
        val contextOrder = contextModel?.rankedContinuations(history, conversation.takeIf { opening && prefix.isEmpty() })
            ?: emptySequence()
        val contextual = contextOrder.filter { TypedLexicon.key(it).startsWith(key) && allowedContext(it) }
            .take(MAX_KEYBOARD_SUGGESTIONS).toList()
        val hasCompletions = exactId != null && (contextual + base).any { word ->
            val candidate = TypedLexicon.key(word)
            candidate.length > key.length && candidate.startsWith(key)
        }
        if (russian && key.length == 2 && exact == null && base.isEmpty() && contextual.isEmpty() && lexicon != null) {
            val expanded = lexicon.completionsWithMissingVowel(key, allowed)
            if (expanded.isNotEmpty()) return Result(completions(continued + expanded), personalSpellings = spellings)
        }
        // A well-supported long stem is more useful as a completion than as a spelling guess.
        // This is the strip's ranking only; the space-key correction policy stays separate.
        if (exact == null && key.length >= 6 && base.size >= 3) {
            return Result(completions(continued + contextual + base), personalSpellings = spellings)
        }
        val checkKnownSpelling = russian && exactId != null
        val canCorrectFromContext = checkKnownSpelling && learned.isEmpty() && contextOrder.iterator().hasNext()
        val shortEnglish = if (!russian && exact == null && prefix.length == 3 && !cancelled())
            lexicon?.englishShortSuggestions(prefix, cancelled).orEmpty() else emptyList()
        val spelling = if (shortEnglish.isNotEmpty()) shortEnglish
            else if ((!hasCompletions || canCorrectFromContext) && !protectExactSpelling && prefix.length >= 3 && !cancelled())
                lexicon?.correct(prefix, limit = if (checkKnownSpelling) 8 else 3, cancelled = cancelled).orEmpty()
            else emptyList()
        val likelyEdits = if (checkKnownSpelling && lexicon != null && exactId != null) {
            val frequency = lexicon.frequency(exactId)
            spelling.filter { word ->
                TypedLexicon.key(word) != key && allowed(word) &&
                    lexicon.contextId(word)?.let { lexicon.frequency(it) > frequency } == true
            }.sortedByDescending { word ->
                val candidate = TypedLexicon.key(word)
                val changed = if (candidate.length == key.length) key.indices.singleOrNull { key[it] != candidate[it] } else null
                changed != null && lexicon.adjacentKeys(key[changed], candidate[changed]) == true
            }
        } else emptyList()
        val spatial = if (exact == null && taps.isNotEmpty() && !cancelled()) {
            val contextWords = contextOrder.take(12).map(TypedLexicon::key).toSet()
            lexicon?.decodeTaps(prefix, taps, contextWords, cancelled)
                ?.takeIf(allowed)
        } else null
        val contextualEdit = if (exact != null && learned.isEmpty() && likelyEdits.isNotEmpty()) {
            val options = likelyEdits.mapTo(mutableSetOf(key), TypedLexicon::key)
            contextOrder.firstOrNull { TypedLexicon.key(it) in options }
                ?.takeUnless { TypedLexicon.key(it) == key }
        } else null
        // A valid prefix can keep its completions and the one spelling supported by context.
        val visibleEdits = if (hasCompletions) emptyList() else likelyEdits
        val visibleSpelling = if (hasCompletions) emptyList() else spelling
        val recommendation = (contextualEdit ?: visibleEdits.firstOrNull() ?: visibleSpelling.firstOrNull()
            ?: spatial.takeIf { prefix.length > 2 })?.takeIf {
            learned.isEmpty() && !it.equals(prefix, ignoreCase = true) && allowed(it)
        }?.lowercase(Locale.ROOT)
        val leading = if (contextualEdit == null) listOfNotNull(exact, recommendation, spatial)
            else listOfNotNull(recommendation, exact, spatial)
        val frequentCompound = base.firstOrNull { !it.equals(prefix, ignoreCase = true) }
            ?.takeIf { russian && exact != null && '-' !in prefix && '-' in it }
        val words = completions((leading + continued + listOfNotNull(frequentCompound) + visibleEdits + contextual + base + visibleSpelling)
            .map { it.lowercase(Locale.ROOT) })
        return Result(words, recommendation, spellings)
    }
}

internal fun hasNameCase(word: String) = word.firstOrNull()?.isUpperCase() == true && word.any(Char::isLowerCase)

internal fun deferRussianName(word: String, prefix: String, lexicon: TypedLexicon?, keepPlaces: Boolean,
    isPlaceOnly: (Int) -> Boolean): Boolean {
    if (word.equals(prefix, ignoreCase = true)) return false
    val id = lexicon?.id(word)
    if (!hasNameCase(word) && (id == null || lexicon?.word(id)?.let(::hasNameCase) != true)) return false
    return !keepPlaces || id == null || !isPlaceOnly(id)
}

internal fun prefersOrdinaryCompletions(prefix: String, namedContinuations: Boolean) =
    prefix.length >= 3 && !namedContinuations && prefix.first().isLowerCase()

// Offer these only in the strip when a direct two-letter prefix has no completions.
internal fun TypedLexicon.completionsWithMissingVowel(prefix: String, allowed: (String) -> Boolean): List<String> {
    if (prefix.length != 2 || prefix.any { it !in "бвгджзйклмнпрстфхцчшщ" }) return emptyList()
    return "аеиоуыэюя".flatMap { vowel ->
        complete("${prefix[0]}$vowel${prefix[1]}", MAX_KEYBOARD_SUGGESTIONS, allowed)
    }.mapNotNull { word -> id(word)?.let { word to frequency(it) } }
        .filter { it.second > 1 }
        .sortedByDescending { it.second }
        .map { it.first }
        .distinctBy(TypedLexicon::key)
        .take(MAX_KEYBOARD_SUGGESTIONS)
}
