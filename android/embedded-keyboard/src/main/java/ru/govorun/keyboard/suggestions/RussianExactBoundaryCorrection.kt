// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p
import ru.govorun.keyboard.suggestions.RussianCorrectionRanker.Companion.JOINED_NEGATIVE
import ru.govorun.keyboard.suggestions.RussianCorrectionRanker.Companion.SEPARATE_NEGATIVE

/** A dictionary-confirmed negative verb needs no candidate search when the space key is pressed. */
internal fun RussianCorrectionRanker.exactNegativeSplit(surface: String): String? {
    val raw = TypedLexicon.key(surface)
    val flags = negativeFlags(raw)
    if (flags and SEPARATE_NEGATIVE == 0 || flags and JOINED_NEGATIVE != 0) return null
    if (dictionary.contextId(raw) != null || tables.evidence(raw, -1) and 1 != 0) return null
    return surface.substring(0, 2) + " " + surface.substring(2)
}

internal fun RussianCorrectionRanker.exactInitialSpaceSplit(surface: String): String? {
    val table = missingSpace ?: return null
    if (surface.length !in 4..14 || !table.supportsInitial(surface.first().lowercaseChar())) return null
    val raw = TypedLexicon.key(surface)
    if (raw.any { it !in 'а'..'я' } || surface.drop(1).any(Char::isUpperCase)) return null
    val first = raw.take(1)
    if (RussianCaseGovernment.prepositionCase(first) != 0) return null
    val initial = dictionary.contextId(first) ?: return null
    val grammar = boundaryGrammar ?: return null
    // A letter name or interjection can also be an independently attested conjunction.
    if (grammar.isSpeakerPronoun(initial)) return null
    val right = raw.substring(1)
    val id = dictionary.preferredCorrectionId(right) ?: return null
    if (dictionary.frequency(id) < 150 || !dictionary.word(id).all(Char::isLowerCase) ||
        !dictionary.predictions.allows(right)) return null
    if (!absentFromLexicon(raw, verifyFragments = true, protectPlaces = true)) return null
    // An alternative cut needs phrase evidence. Two unrelated dictionary entries are insufficient.
    for (cut in 2 until raw.length) {
        val leftId = dictionary.contextId(raw.substring(0, cut)) ?: continue
        val rightId = dictionary.contextId(raw.substring(cut)) ?: continue
        if (context.count(leftId, rightId) != 0 || (conversation?.count(leftId, rightId) ?: 0) != 0) return null
    }
    return surface.substring(0, 1) + " " + surface.substring(1)
}

internal fun RussianCorrectionRanker.exactRecordedPrepositionSplit(surface: String, cases: RussianCaseCompletions?): String? {
    if (cases == null || surface.length !in 4..14 || surface.drop(1).any(Char::isUpperCase)) return null
    val raw = TypedLexicon.key(surface)
    val cut = prepositions?.exactCut(raw, minimum = 16) ?: return null
    val first = dictionary.contextId(raw.substring(0, cut)) ?: return null
    val second = dictionary.contextId(raw.substring(cut)) ?: return null
    if (!cases.prepositionGoverns(first, second) ||
        !absentFromLexicon(raw, verifyFragments = true, protectPlaces = true)) return null
    return surface.substring(0, cut) + " " + surface.substring(cut)
}

internal fun RussianCorrectionRanker.prepositionSplit(surface: String, allowEdit: Boolean, expired: () -> Boolean): String? {
    val raw = TypedLexicon.key(surface)
    if (expired() || dictionary.contextId(raw) != null) return null
    val split = prepositions?.replacement(surface, raw, allowEdit, expired) ?: return null
    if (expired() || !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    if (TypedLexicon.key(split.replace(" ", "")) != raw) {
        // Ambiguous hits may already contain two recognizable words without changing a letter.
        for (cut in 1 until raw.length) {
            if (expired()) return null
            if (dictionary.contextId(raw.substring(0, cut)) != null && dictionary.contextId(raw.substring(cut)) != null) return null
        }
    }
    val competing = search.find(raw, 1, 16, 8_000, expired)
    return split.takeIf { competing.complete && !expired() && competing.hits.none { it.count >= 50 } }
}

/** A phrase can rank well without being safe to insert when the user finishes a single word. */
internal fun RussianCorrectionRanker.resolveProposedSplit(surface: String, phrase: String, taps: List<List<TypedLexicon.TapOption>>,
    expired: () -> Boolean, counts: RussianContextCounts? = null): String? {
    if (expired()) return null
    val raw = TypedLexicon.key(surface)
    if (raw.startsWith("не") && phrase.equals("не " + surface.substring(2), ignoreCase = true) &&
        exactNegativeSplit(surface) != null) return phrase
    if (dictionary.contextId(raw) != null || tables.evidence(raw, -1) and 1 != 0) return null
    if (raw.length !in 4..14 || taps.size != raw.length) return null
    if (counts != null && verifiedMissingSpace(surface, raw, phrase, taps, counts) && !expired()) return phrase
    if (!unlistedSpelling(raw, protectPlaces = true)) return null
    // A single extra final tap can also look like a separate one-letter word.
    if (surface.last().equals(surface[surface.lastIndex - 1], ignoreCase = true)) {
        val stem = surface.dropLast(1)
        if (phrase.equals("$stem ${surface.last()}", ignoreCase = true)) {
            dictionary.repeatedLetterCorrection(surface, expired)?.let { candidate ->
                if (candidate.equals(stem, ignoreCase = true)) return candidate
            }
        }
    }
    return dictionary.uniqueAdjacentWord(raw, taps, search.find(raw, 1, 24, 24_000, expired)).takeUnless { expired() }
}

/** The ranker already chose these two words. Confirm precisely one lost separator,
 * even when that typo is present in informal messages. Protect actual lexical forms. */
private fun RussianCorrectionRanker.verifiedMissingSpace(
    surface: String, raw: String, phrase: String, taps: List<List<TypedLexicon.TapOption>>, counts: RussianContextCounts,
): Boolean {
    val split = phrase.indexOf(' ')
    if (split !in 2..raw.length - 2 || phrase.length != raw.length + 1 ||
        surface.drop(1).any { !it.isLowerCase() } || TypedLexicon.key(phrase.removeRange(split, split + 1)) != raw ||
        negativeFlags(raw) and JOINED_NEGATIVE != 0 ||
        !absentFromLexicon(raw, verifyFragments = true, protectPlaces = true)) return false
    val prior = standalone?.spellingPrior(raw) ?: return false
    if (prior.reference != 0 || prior.corpus > 0) return false
    val first = dictionary.contextId(raw.substring(0, split)) ?: return false
    val second = dictionary.contextId(raw.substring(split)) ?: return false
    return frequentPair(first, second, counts) && taps.indices.all { i ->
        taps[i].any { it.letter.lowercaseChar() == raw[i] }
    }
}

/** Restore boundaries only where the written letters form a supported, unambiguous phrase. */
internal fun RussianCorrectionRanker.exactSpaceSplit(surface: String, history: List<String>, expired: () -> Boolean): String? {
    val raw = TypedLexicon.key(surface)
    if (expired() || raw.length !in 4..14 || raw.any { it !in 'а'..'я' } ||
        !absentFromLexicon(raw, verifyFragments = true, protectPlaces = true)) return null
    val prior = standalone?.spellingPrior(raw) ?: return null
    if (prior.reference != 0 || prior.corpus > 0) return null
    val last = history.lastOrNull()?.let(dictionary::contextId)
    if (prior.conversation > 0 && last == null) return null
    val split = boundaries.exact(surface, raw, last, expired)?.text ?: return null
    val parts = split.split(' ')
    if (parts.any { part ->
        val id = dictionary.id(part) ?: return@any true
        !dictionary.word(id).all(Char::isLowerCase) || !dictionary.predictions.allows(part)
    }) return null
    // A joined form found only in messages can itself be a missed space.
    // Require independent evidence both for the replacement and for its immediate context.
    if (prior.conversation > 0) {
        val dialog = conversation ?: return null
        if (parts.size != 2 || last == null || parts.any { it.length < 3 }) return null
        val first = dictionary.contextId(parts.first()) ?: return null
        val second = dictionary.contextId(parts.last()) ?: return null
        val occurrences = dialog.count(first, second)
        if (occurrences < 16 || ln1p(occurrences.toDouble()) <= prior.conversation ||
            dialog.count(last, first) < 4) return null
        for (cut in 1 until raw.length) {
            if (expired()) return null
            if (cut != parts.first().length && dictionary.contextId(raw.substring(0, cut)) != null &&
                dictionary.contextId(raw.substring(cut)) != null) return null
        }
    }
    // A repeated final key is also compatible with a one-letter word.
    if (parts.last().length == 1 && raw[raw.lastIndex] == raw[raw.lastIndex - 1] &&
        dictionary.repeatedLetterCorrection(surface, expired) != null) return null
    return split.takeUnless { expired() }
}

/** Back off to the typed letters when the phrase table has no decisive result. */
internal fun RussianCorrectionRanker.spaceBackoff(surface: String, expired: () -> Boolean): String? {
    val raw = TypedLexicon.key(surface)
    if (expired() || raw.length !in 4..20 || raw.any { it !in 'а'..'я' } ||
        !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    val recorded = prepositions?.exactCut(raw, minimum = 5)
    val cut = recorded ?: boundaries.commonWordCut(raw, expired) ?: return null
    val competing = search.find(raw, 1, 16, 8_000, expired)
    if (!competing.complete || expired()) return null
    val hasCompetingWord = competing.hits.any { hit ->
        val spelling = TypedLexicon.key(dictionary.word(hit.id))
        if (recorded == null) hit.count >= 25 || (hit.count >= 3 && plausibleOneKeyEdit(raw, spelling))
        else hit.count >= 50 && plausibleOneKeyEdit(raw, spelling)
    }
    return if (hasCompetingWord || expired()) null else surface.substring(0, cut) + " " + surface.substring(cut)
}

/** A possible cut is still useful as a suggestion if the phrase is absent. */
internal fun RussianCorrectionRanker.initialKeyCorrection(
    surface: String, history: List<String>, counts: RussianContextCounts?,
    expired: () -> Boolean, offer: ((String) -> Unit)? = null,
    cases: RussianCaseCompletions? = null,
): String? {
    val split = exactInitialSpaceSplit(surface) ?: return null
    val raw = TypedLexicon.key(surface)
    if (missingSpace?.candidate(raw)?.text == TypedLexicon.key(split)) return split
    val tail = raw.substring(1)
    val rivals = search.find(raw, 1, 24, 8_000, expired)
    if (!rivals.complete || expired()) {
        offer?.invoke(split)
        return null
    }
    val ambiguous = rivals.hits.any {
        dictionary.word(it.id) != tail && dictionary.predictions.allows(dictionary.word(it.id))
    }
    // A duplicated first tap and a conjunction yield the same literal input.
    // Use the existing context counts only when both readings are possible.
    if (raw[0] == raw[1] && history.isNotEmpty() && counts != null &&
        dictionary.repeatedLetterCorrection(raw, expired) == tail) {
        val choice = resolveInitialRepeat(raw, history, counts, split, ambiguous, cases)
        if (choice != null) return choice.takeUnless { expired() }
    }
    if (!ambiguous) return split.takeUnless { expired() }
    offer?.invoke(split)
    return null
}

internal data class InitialReadings(val word: String, val split: String)

/** A neutral decision must survive both the background search and an early delimiter. */
internal fun RussianCorrectionRanker.unresolvedInitial(
    surface: String, history: List<String>, counts: RussianContextCounts?, cases: RussianCaseCompletions?,
): InitialReadings? {
    if (surface.length !in 4..14 || !surface[0].equals(surface[1], ignoreCase = true)) return null
    val split = exactInitialSpaceSplit(surface) ?: return null
    val raw = TypedLexicon.key(surface)
    val tail = raw.substring(1)
    if (history.lastOrNull()?.equals(raw.take(1), ignoreCase = true) == true ||
        dictionary.repeatedLetterCorrection(raw) != tail) return null
    if (counts != null && history.isNotEmpty() &&
        resolveInitialRepeat(raw, history, counts, split, false, cases) != null) return null
    return InitialReadings(tail, split)
}

private fun RussianCorrectionRanker.resolveInitialRepeat(
    raw: String, history: List<String>, counts: RussianContextCounts, split: String, ambiguous: Boolean,
    cases: RussianCaseCompletions?,
): String? {
    val tail = raw.substring(1)
    val word = dictionary.contextId(tail) ?: return null
    val last = dictionary.contextId(history.last()) ?: return null
    val initial = dictionary.contextId(raw.take(1)) ?: return null
    val joined = history.size >= 2 && counts.hasLongContext(history, word)
    val separate = counts.evidence(history + raw.take(1), word..word, includeSkip = false)
    // An alternative single edit blocks the split unless both preceding
    // words confirm the full phrase and the unsplit form lacks that support.
    if (ambiguous) return split.takeIf { separate[2] != null && !joined }
    if (separate[1] != null || separate[2] != null) return split.takeUnless { joined }
    if (joined || cases?.prepositionGoverns(last, word) == true) return tail

    val pair = counts.hasPair(last, word)
    val direct = context.count(last, word) > 0 || (conversation?.count(last, word) ?: 0) > 0
    if (!pair && !direct) return null
    val beforeInitial = counts.hasPair(last, initial)
    if (separate[0] == null && pair && (!beforeInitial || direct)) return tail

    // A weak word pair can break the tie only when none of the existing
    // tables records the previous word followed by this conjunction.
    return tail.takeIf {
        !beforeInitial && context.count(last, initial) == 0 &&
            (conversation?.count(last, initial) ?: 0) == 0
    }
}
