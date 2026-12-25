// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.text.InputType
import java.util.Locale
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.ui.MAX_KEYBOARD_SUGGESTIONS

internal class RussianSuggestionGrammar(
    private val data: CorrectionData,
    language: String,
    private val prefix: String,
    textContext: KeyboardTextContext.Context,
    type: Int,
) {
    private val variation = type and InputType.TYPE_MASK_VARIATION
    val namedContinuations = language == "ru" && !textContext.lookup &&
        (variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME || variation == InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS ||
            textContext.personalHistory.lastOrNull()?.let { data.cases?.introducesProperContinuation(it) } == true)
    val namePart = if (namedContinuations && prefix.length >= 2) {
        textContext.personalHistory.lastOrNull()?.let { data.cases?.requestedNamePart(it) }
            ?: RussianCaseCompletions.NamePart.ANY.takeIf { variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME }
    } else null
    val previousWord = textContext.predictionHistory.lastOrNull()?.takeIf {
        language == "ru" && textContext.contextualPrefixHistory.lastOrNull()?.isLetter() == true
    }
    val prepositionCases = previousWord?.let { RussianCaseGovernment.prepositionCase(TypedLexicon.key(it)) } ?: 0
    val previousPreposition = previousWord.takeIf { prepositionCases != 0 && prefix.length <= 1 }
    val placeCases = if (prefix.length >= 2) prepositionCases else 0
    val preferredPlaceCase = data.cases?.preferredPlaceCase(textContext.predictionHistory, placeCases) ?: 0
    val relativeAgreement = if (language == "ru")
        data.cases?.relativePronounAgreement(textContext.predictionHistory) ?: 0 else 0
    val subject = if (language == "ru" && textContext.opening && prefix.length <= 3)
        data.cases?.openingSubject(textContext.personalHistory) ?: 0 else 0
    private val completedCases by lazy(LazyThreadSafetyMode.NONE) {
        if (language != "ru" || textContext.lookup || prefix.length < 4) 0
        else previousWord?.let { data.cases?.completedNounCases(prefix, it) } ?: 0
    }

    fun trimAfterCompletedNoun(ranked: Pair<List<String>, List<String>>,
        preserveAlternatives: Boolean): Pair<List<String>, List<String>> {
        if (preserveAlternatives || completedCases == 0) return ranked
        val cases = data.cases ?: return ranked
        val (words, raw) = ranked
        val literal = TypedLexicon.key(prefix)
        if (raw.none { TypedLexicon.key(it) == literal }) return ranked
        val kept = raw.indices.filter { index ->
            val term = raw[index]
            // Keep extensions that can fill the same noun slot after the modifier.
            term.length <= prefix.length || !TypedLexicon.key(term).startsWith(literal) ||
                !term.all(Char::isLetter) || cases.agreesAsNoun(term, completedCases)
        }
        return if (kept.size == raw.size) ranked else kept.map(words::get) to kept.map(raw::get)
    }

    fun agreesWithSubject(word: String) = subject == 0 || word.equals(prefix, ignoreCase = true) ||
        data.cases?.contradictsOpeningSubject(word, subject) != true
    fun orderedPlaces(words: List<String>) = data.cases?.preferPlaceForms(words, preferredPlaceCase, prefix) ?: words
    fun orderedForms(words: List<String>) =
        orderedPlaces(data.cases?.preferAgreeingRelatives(words, relativeAgreement) ?: words)
    fun compatibleWithContext(word: String) = agreesWithSubject(word) &&
        (previousPreposition == null || data.cases?.incompatibleAfterPreposition(previousPreposition, word) != true)
    fun isPlace(word: String) = data.lexicon?.contextId(word)?.let { data.cases?.isPlaceOnly(it) } == true
    fun compatiblePlace(word: String) = placeCases == 0 || previousWord == null || !isPlace(word) ||
        data.cases?.incompatibleAfterPreposition(previousWord, word) != true
}

internal inline fun formatContextualSuggestions(
    chosen: List<String>, prefix: String, capitals: Boolean, display: (String) -> String,
): List<String> = chosen.map { word ->
    when {
        capitals -> word.uppercase(Locale.ROOT)
        prefix.firstOrNull()?.isUpperCase() == true -> display(word).replaceFirstChar(Char::uppercase)
        else -> display(word)
    }
}

internal fun formatTypedSuggestions(
    words: List<String>, planned: String?, replacement: String?, prefix: String,
    capitals: Boolean, salutationNames: List<String>, personalSpellings: Set<String>,
    cases: RussianCaseCompletions?, previous: String?, display: (String) -> String,
): List<String> = words.map {
    if (it == planned && replacement != null) replacement
    else if (it == prefix) it
    else if (capitals) it.uppercase(Locale.ROOT)
    else if (it in salutationNames) it
    else if (it in personalSpellings && prefix.firstOrNull()?.isUpperCase() != true)
        cases?.capitalizedName(it, previous) ?: it
    else if (prefix.firstOrNull()?.isUpperCase() == true) display(it).replaceFirstChar(Char::uppercase)
    else display(it)
}

// Keep the first continuation for a manual option. Leave room for the original
// spelling that may still be prepended by the editor.
internal fun offerShortNeighbor(panel: Pair<List<String>, List<String>>, spelling: String,
    automatic: Boolean): Pair<List<String>, List<String>> {
    val items = panel.first.zip(panel.second).filterNot { it.first.equals(spelling, ignoreCase = true) }.toMutableList()
    items.add(if (automatic || items.isEmpty()) 0 else 1, spelling to spelling.lowercase(Locale.ROOT))
    return items.take(MAX_KEYBOARD_SUGGESTIONS).unzip()
}

internal fun RussianContextRanker.Input.refineTyped(
    prefix: String, shown: List<String>, raw: List<String>, native: List<String>, literal: Boolean, unknown: Boolean,
    allowed: (String) -> Boolean,
) = when {
    prefix.length == 1 -> refineFirstLetter(prefix, shown, raw, native, allowed)
    prefix.length in 2..3 && (!unknown || prefix in shown) ->
        refineLaterLetters(prefix.takeIf { literal }, shown, raw, native, allowed)
    else -> null
}

internal fun retainPrefixReading(
    panel: Pair<List<String>, List<String>>, prefix: String, alternative: String?, literal: Boolean,
): Pair<List<String>, List<String>> {
    if (alternative == null) return panel
    val slot = if (literal && prefix !in panel.first) 1 else 2
    if (panel.first.size < slot) return panel
    for (index in 0..minOf(slot, panel.first.lastIndex)) {
        val shown = panel.first[index]
        if (shown.equals(alternative, true) || ' ' in shown) return panel
        if (shown.startsWith(prefix, true)) continue
        // At the side only, prefer a confirmed one-key edit to dropping
        // multiple trailing keys. Keep other spellings and single deletions.
        if (index != slot || alternative.length != prefix.length ||
            shown.length >= prefix.length - 1 || !prefix.startsWith(shown, true)) return panel
    }
    val items = panel.first.zip(panel.second).filterNot { it.first.equals(alternative, true) }.toMutableList()
    items.add(slot, alternative to alternative.lowercase(Locale.ROOT))
    return items.take(MAX_KEYBOARD_SUGGESTIONS).unzip()
}
