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
) {
    private val vocabulary = PersonalDictionary.profile(context).vocabulary(language)
    private val memory = vocabulary.words
    private val russian = language == "ru"
    private val caseForms by lazy { if (russian) TypingCompletionData.cases(context.assets) else null }

    data class Result(val words: List<String>, val recommendation: String? = null,
        val personalSpellings: Set<String> = emptySet(), val caseCompletion: String? = null)

    fun lookupCompletions(prefix: String, personalize: Boolean, permitted: (String) -> Boolean): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val blocked = KeyboardLearning.hiddenWords(context)
        val userAllows: (String) -> Boolean = { it.lowercase(Locale.ROOT) !in blocked && permitted(it) }
        val allowed: (String) -> Boolean = { userAllows(it) && lexicon?.predictions?.allows(it) != false }
        val exact = lexicon?.displayCase(prefix)?.takeIf(allowed)
        return (listOfNotNull(exact) + personalCompletions(prefix, personalize, userAllows) +
            hyphens?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS).orEmpty().filter(allowed) +
            lexicon?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS, allowed).orEmpty())
            .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
    }

    private fun personalCompletions(prefix: String, personalize: Boolean, allowed: (String) -> Boolean): List<String> {
        if (prefix.length < 2 || !personalize || !memory.available()) return emptyList()
        return listOfNotNull(vocabulary.completion(prefix, allowed))
    }

    fun suggest(prefix: String, personalize: Boolean, history: List<String>,
        taps: List<List<TypedLexicon.TapOption>> = emptyList(),
        protectExactSpelling: Boolean = false,
        opening: Boolean = false,
        personalNext: List<PersonalContinuations.Prediction> = emptyList(),
        nextWords: List<String>? = null,
        caseHistory: List<String> = history,
        phraseCompletions: List<String> = emptyList(),
        permitted: (String) -> Boolean,
        cancelled: () -> Boolean = { false }): Result {
        val key = TypedLexicon.key(prefix)
        val blocked = KeyboardLearning.hiddenWords(context)
        val userAllows: (String) -> Boolean = { it.lowercase(Locale.ROOT) !in blocked && permitted(it) }
        val allowed: (String) -> Boolean = { userAllows(it) && lexicon?.predictions?.allows(it) != false }
        val learned = personalCompletions(prefix, personalize, userAllows)
        val personal = (personalNext.map { it.word } + learned).distinctBy(TypedLexicon::key)
            .let { if (prefix.isEmpty()) it else it.take(1) }
        val spellings = personal.toSet()
        fun display(word: String) = if (word in spellings) word else lexicon?.predictions?.display(word) ?: word
        fun completions(general: List<String>, leading: List<String> = emptyList()) =
            (leading.filter { allowed(it) || it in spellings && userAllows(it) } +
                personal.filter(userAllows) + general.filter(allowed)).map(::display).distinctBy(TypedLexicon::key).take(MAX_KEYBOARD_SUGGESTIONS)
        if (prefix.isEmpty() && nextWords != null) {
            val words = PersonalContinuations.withPublicWords(nextWords.filter(allowed), personalNext)
                .filter(userAllows).distinctBy(TypedLexicon::key).toMutableList()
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
                    if (allowed(word) && seen.add(TypedLexicon.key(word))) words.add(word)
                    if (words.size >= 3) break
                }
            }
            return Result(words.take(MAX_KEYBOARD_SUGGESTIONS).map(::display), personalSpellings = spellings)
        }
        val base = lexicon?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS, allowed).orEmpty()
        val exactId = lexicon?.id(prefix)
        val exact = lexicon?.displayCase(prefix) ?: prefix.takeIf { protectExactSpelling }
        val repairedSpelling = (hyphens?.correction(prefix, adjacentTap = true)
            ?: if (russian && exact == null) lexicon?.let { it.restoredInfinitiveId(prefix)?.let(it::word) } else null)?.takeIf(allowed)
        val compounds = (listOfNotNull(repairedSpelling) + hyphens?.complete(prefix, MAX_KEYBOARD_SUGGESTIONS).orEmpty())
            .filter(allowed)
        if (compounds.isNotEmpty()) {
            val correction = repairedSpelling?.takeIf { exact == null && learned.isEmpty() }
            val words = completions(listOfNotNull(exact, correction) + compounds + base)
            return Result(words, correction, spellings)
        }
        if (russian && prefix.length >= 2 && caseHistory.isNotEmpty()) {
            val grammar = caseForms
            val governed = grammar?.governedForm(prefix, caseHistory, onCommit = false)?.takeIf(allowed)
            val matching = grammar?.complete(caseHistory, prefix, personal, allowed, cancelled).orEmpty()
            val keepSubject = governed != null && grammar?.permitsNominativeSubject(caseHistory) == true
            val forms = when {
                governed == null -> matching
                keepSubject -> listOfNotNull(exact, governed) + matching
                else -> listOfNotNull(governed, exact) + matching
            }
            val attested = if (governed == null && (exactId == null || grammar?.keepsLiteral(exactId, caseHistory) != true))
                phraseCompletions.filter(allowed) else emptyList()
            if (forms.isNotEmpty() || attested.isNotEmpty()) {
                val localOnly = personal.firstOrNull { grammar?.unclassified(it) == true && allowed(it) }
                val words = completions(listOfNotNull(exact) + base, listOfNotNull(localOnly) + attested + forms)
                val leader = attested.firstOrNull() ?: forms.first()
                val extendsPrefix = (key.length >= 3 || attested.isNotEmpty()) && leader.length > prefix.length &&
                    personal.none { it.equals(prefix, ignoreCase = true) } &&
                    (exactId == null || grammar?.keepsLiteral(exactId, caseHistory) != true)
                val completion = leader.takeIf { it == words.firstOrNull() && (it == governed || extendsPrefix) }
                return Result(words, personalSpellings = spellings, caseCompletion = completion)
            }
        }
        val contextOrder = contextModel?.rankedContinuations(history, conversation.takeIf { opening && prefix.isEmpty() })
            ?: emptySequence()
        val contextual = contextOrder.filter { TypedLexicon.key(it).startsWith(key) && allowed(it) }.take(MAX_KEYBOARD_SUGGESTIONS).toList()
        if (russian && key.length == 2 && exact == null && base.isEmpty() && contextual.isEmpty() && lexicon != null) {
            val expanded = lexicon.completionsWithMissingVowel(key, allowed)
            if (expanded.isNotEmpty()) return Result(completions(expanded), personalSpellings = spellings)
        }
        // A well-supported long stem is more useful as a completion than as a spelling guess.
        // This is the strip's ranking only; the space-key correction policy stays separate.
        if (exact == null && key.length >= 6 && base.size >= 3) {
            return Result(completions(contextual + base), personalSpellings = spellings)
        }
        val checkKnownSpelling = russian && exactId != null
        val shortEnglish = if (!russian && exact == null && prefix.length == 3 && !cancelled())
            lexicon?.englishShortSuggestions(prefix, cancelled).orEmpty() else emptyList()
        val spelling = if (shortEnglish.isNotEmpty()) shortEnglish
            else if (!protectExactSpelling && prefix.length >= 3 && !cancelled())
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
        // Use corpus context to order the visible alternatives. The commit policy is separate.
        val recommendation = (contextualEdit ?: likelyEdits.firstOrNull() ?: spelling.firstOrNull()
            ?: spatial.takeIf { prefix.length > 2 })?.takeIf {
            learned.isEmpty() && !it.equals(prefix, ignoreCase = true) && allowed(it)
        }?.lowercase(Locale.ROOT)
        val leading = if (contextualEdit == null) listOfNotNull(exact, recommendation, spatial)
            else listOfNotNull(recommendation, exact, spatial)
        val words = completions((leading + likelyEdits + contextual + base + spelling).map { it.lowercase(Locale.ROOT) })
        return Result(words, recommendation, spellings)
    }
}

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
