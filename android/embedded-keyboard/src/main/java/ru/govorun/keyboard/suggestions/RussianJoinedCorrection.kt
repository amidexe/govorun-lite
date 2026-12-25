// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

/** An edit-distance proposal alone never authorizes a deletion. When the two
 * searches agree, also verify that the tap cannot finish or start either word. */
internal fun RussianCorrectionRanker.confirmSpaceRecovery(
    surface: String, history: List<String>, cases: RussianCaseCompletions?, counts: RussianContextCounts?,
    suggested: String?, expired: () -> Boolean,
): String? {
    if (expired()) return null
    if (suggested != null && suggested.length != surface.length) {
        // A missing space plus one substitution adds exactly the separator.
        // Never commit a different reading from the one already offered.
        if (counts == null || suggested.length != surface.length + 1) return null
        return confirmedJoinedPair(surface, history, cases, counts, expired, suggested)
    }
    val slip = readMistypedSpace(surface, history, counts, expired)?.takeUnless { it.needsChoice }?.text
    if (suggested != null) return slip?.takeIf { it == suggested && !competingLetter(it, expired) }
    return slip ?: counts?.let { confirmedJoinedPair(surface, history, cases, it, expired, null) }
}

// The space tap could be part of a word ending or the start of the next word.
// Without context, even a different word break next to that tap is ambiguous.
private fun RussianCorrectionRanker.competingLetter(phrase: String, expired: () -> Boolean): Boolean {
    val left = phrase.substringBefore(' ')
    val right = phrase.substringAfter(' ')
    return ('а'..'я').any { letter ->
        expired() || dictionary.contextId(left + letter) != null || dictionary.contextId(letter + right) != null
    }
}

/** Only consider two complete words. A spelling one edit away can be a better
 * explanation of the same taps, even when it did not win an automatic edit. */
private fun RussianCorrectionRanker.noSingleReading(raw: String, expired: () -> Boolean): Boolean {
    if (expired()) return false
    val single = search.find(raw, 1, 16, 8_000, expired)
    return single.complete && single.hits.isEmpty() && !expired()
}

internal fun singleSlipOrExact(raw: String, joined: String): Boolean {
    if (raw.length != joined.length) return false
    var changed = false
    for (i in raw.indices) {
        if (raw[i] == joined[i]) continue
        if (changed) return false
        changed = true
    }
    return true
}

/** Reuse the strip's unique candidate. Require longer context for short
 * readings. Two corrected letters remain manual. */
internal fun RussianCorrectionRanker.confirmedJoinedPair(
    surface: String, history: List<String>, cases: RussianCaseCompletions?,
    counts: RussianContextCounts, expired: () -> Boolean, suggested: String?,
): String? {
    if (surface.length !in 6..18 || expired()) return null
    val needsFrequentPair = surface.length < 8 && (history.isEmpty() || suggested != null)
    val raw = TypedLexicon.key(surface)
    if (!unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    val exact = if (needsFrequentPair) null else manualExactPair(surface, history, cases, counts, expired)
    val phrase = exact ?: manualSpacePair(surface, counts, history, expired) ?: return null
    if (suggested != null && phrase != suggested) return null
    val left = TypedLexicon.key(phrase.substringBefore(' '))
    val right = TypedLexicon.key(phrase.substringAfter(' '))
    if (!singleSlipOrExact(raw, left + right)) return null
    val first = dictionary.contextId(left) ?: return null
    val second = dictionary.contextId(right) ?: return null
    if (!counts.hasPair(first, second)) return null
    val intact = raw == left + right
    if (!intact && mayContainSpaceTap(raw)) return null
    // A single neighbouring key plus one missing separator is recoverable without a
    // preceding word only if all three frequency tables support this exact phrase.
    val frequent = !intact && minOf(left.length, right.length) >= 2 && frequentPair(first, second, counts)
    if (!frequent && (needsFrequentPair || !intact && raw.length < 7)) return null
    val attested = attestedPair(first, second)
    // manualSpacePair rejects ties and non-neighbour substitutions. Two
    // long words with independent pair evidence can stand without a trigram.
    val corroborated = frequent || !intact && minOf(left.length, right.length) >= 4 && attested
    if (!corroborated && (suggested != null || history.isEmpty() ||
            !counts.hasLongContext(history + left, second))) return null
    // A long intact second word is stronger evidence than a short ending.
    // For altered letters require a separate source or an extra word of context.
    if (!attested && (raw.length < 8 || right.length < 4 ||
            !intact && (left.length < 3 || !counts.hasLongContext(history, first)))) return null
    return phrase.takeIf { noSingleReading(raw, expired) }
}

internal fun RussianCorrectionRanker.frequentPair(first: Int, second: Int, counts: RussianContextCounts) =
    counts.pairCount(first, second) >= 32 && context.count(first, second) >= 128 &&
        (conversation?.count(first, second) ?: 0) >= 4

private fun RussianCorrectionRanker.attestedPair(first: Int, second: Int) =
    context.count(first, second) > 0 || (conversation?.count(first, second) ?: 0) > 0

internal data class SpaceReading(val text: String, val needsChoice: Boolean)

internal fun RussianCorrectionRanker.readMistypedSpace(
    surface: String, history: List<String>, counts: RussianContextCounts?, expired: () -> Boolean,
): SpaceReading? {
    if (surface.length !in 5..18 || surface.drop(1).any(Char::isUpperCase) || expired()) return null
    val raw = TypedLexicon.key(surface)
    if (raw.any { it !in 'а'..'я' } || !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    var winner: String? = null
    var needsChoice = false
    for (at in 2..raw.length - 3) {
        if (expired()) return null
        if (!dictionary.aboveSpace(raw[at])) continue
        val left = raw.substring(0, at)
        val right = raw.substring(at + 1)
        val first = dictionary.contextId(left) ?: continue
        val second = dictionary.contextId(right) ?: continue
        val pair = counts != null && counts.hasPair(first, second)
        val contextual = pair && counts.hasLongContext(history + left, second)
        val standalone = history.isEmpty() && attestedPair(first, second)
        if (!pair && !standalone) continue
        val head = raw.substring(0, at + 1)
        if (dictionary.contextId(head) != null || dictionary.contextId(raw.substring(at)) != null) {
            if (!pair) return null
            needsChoice = true
        } else if (contextual) {
            val previous = history.lastOrNull()?.let(dictionary::contextId)
            val possible = tapCandidates.neighboringWords(head, dictionary, expired)
            if (possible.any { id -> counts.hasPair(id, second) || attestedPair(id, second) ||
                    previous != null && counts.hasPair(previous, id) }) needsChoice = true
        }
        val text = "$left $right"
        val phrase = when {
            contextual -> manualExactPair(left + right, history, null, counts, expired)
            standalone -> exactSpaceSplit(left + right, history, expired)
            else -> null
        }
        if (phrase != text) {
            if (!pair || !dictionary.word(first).all(Char::isLowerCase) || !dictionary.word(second).all(Char::isLowerCase)) continue
            if (history.isNotEmpty() || dictionary.contextId(left.dropLast(1)) != null ||
                dictionary.contextId(right.drop(1)) != null || competingLetter(text, expired)) needsChoice = true
        }
        if (winner != null) return null
        winner = text
    }
    return winner?.takeIf { noSingleReading(raw, expired) }?.let { SpaceReading(it, needsChoice) }
}

private fun RussianCorrectionRanker.mayContainSpaceTap(raw: String) = (2..raw.length - 3).any { at ->
    dictionary.aboveSpace(raw[at]) && dictionary.contextId(raw.substring(0, at)) != null &&
        dictionary.contextId(raw.substring(at + 1)) != null
}
