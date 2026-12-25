// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

/**
 * A recorded continuation can break a tie among edits already found by the
 * bounded search. Prefer an unambiguous reading when both taps were wrong.
 * A rival attested with a longer suffix always goes to the ordinary ranker.
 */
internal fun RussianCorrectionRanker.preferredContinuation(
    history: List<String>, counts: RussianContextCounts?, target: Int, rivals: RupPrefixSearch.Result,
    expired: () -> Boolean, requireUnique: Boolean = false,
): Boolean {
    if (counts == null || !rivals.complete || rivals.hits.size >= 24 || expired()) return false
    val last = history.lastOrNull()?.let(dictionary::contextId) ?: return false
    val count = counts.pairCount(last, target)
    if (count == 0) return false
    for (hit in rivals.hits) {
        if (hit.id == target) continue
        val other = counts.pairCount(last, hit.id)
        if (expired() || other >= count || requireUnique && other > 0 ||
            history.size >= 2 && counts.hasLongContext(history, hit.id)) return false
    }
    return !expired()
}

/** Called for entries exactly two letters longer than the typed fragment. */
internal fun RupTable.matchesTwoOmissions(id: Int, raw: String): Boolean {
    var matched = 0
    for (i in 0 until raw.length + 2) {
        if (russianLetter(id, i) == raw[matched]) {
            if (++matched == raw.length) return true
        } else if (i - matched == 2) return false
    }
    return false
}

/** If deleting a repeated key also has support, let the ordinary ranker resolve the tie. */
internal fun RussianCorrectionRanker.supportsDuplicateRemoval(
    raw: String, history: List<String>, counts: RussianContextCounts?,
): Boolean {
    if (counts == null) return false
    for (i in 1..raw.lastIndex) {
        if (raw[i] != raw[i - 1] || i > 1 && raw[i] == raw[i - 2]) continue
        val id = dictionary.contextId(raw.removeRange(i, i + 1)) ?: continue
        if (counts.hasLongContext(history, id)) return true
    }
    return false
}

/**
 * A two-slip reading competes with any one-key correction, including an
 * omission or a repetition. Defer to the ordinary ranker, never commit a rival
 * directly. A partial optional search cannot veto an already verified pair.
 */
internal fun RussianCorrectionRanker.competingEdit(
    raw: String, id: Int, evidence: Long, longContext: Boolean,
    expired: () -> Boolean, support: (Int) -> Long,
    history: List<String>, counts: RussianContextCounts?, alignment: RussianTapAlignment, swap: Boolean,
    cases: RussianCaseCompletions?,
): Boolean {
    val repeated = (1..raw.lastIndex).any { raw[it] == raw[it - 1] }
    // Resolve an unambiguous duplicate with a direct lookup before the optional
    // trie walk. A tight space-key deadline must not favour a double slip.
    val duplicate = repeated && !longContext && dictionary.repeatedLetterCorrection(raw, expired) != null
    if (expired() || duplicate && !swap) return true
    if (longContext && evidence > 0 && !repeated) return false
    val single = search.find(raw, 1, 24, 8_000, expired)
    if (!single.complete || expired()) return duplicate
    val count = dictionary.frequency(id)
    // With no contextual evidence, leave an uncommon double slip available
    // for manual selection. Apply the same common-word floor as for single taps.
    val weak = !longContext && evidence == 0L && count < MIN_COMMON_TAP_COUNT
    val hit = single.hits.maxByOrNull { it.count }
    // A noun can be supported across an agreeing modifier even when
    // the immediate pair is rare. Preserve credible single-edit rivals.
    if (weak && !duplicate && !swap && cases != null && counts != null && history.size >= 2 &&
        (hit == null || hit.count < MIN_NEIGHBOR_FREQUENCY)) {
        val previous = dictionary.contextId(history[history.lastIndex - 1])
        val modifier = dictionary.contextId(history.last())
        if (previous != null && modifier != null && counts.hasSkipPair(previous, id) &&
            cases.modifierAgreesWithNoun(modifier, id) && single.hits.none {
                support(it.id) > 0L || counts.hasPair(modifier, it.id) ||
                    counts.hasSkipPair(previous, it.id) || counts.hasLongContext(history, it.id)
            } && !expired() && tapCandidates.uniquePair(raw, id, expired)) return false
    }
    if (hit == null) return duplicate || weak &&
        !preferredContinuation(history, counts, id, single, expired) && !expired()
    // The strongest single edit can be a missing letter. Defer to the regular
    // ranker in that case, preserving swaps and a better-supported context.
    if (!swap && hit.count >= MIN_NEIGHBOR_FREQUENCY && dictionary.characterCount(hit.id) == raw.length + 1 &&
        (!longContext || counts?.hasLongContext(history, hit.id) == true) && !expired()) return true
    val word = dictionary.word(id)
    val shorter = dictionary.characterCount(hit.id) < raw.length
    // A shifted opening has a stable suffix. A single weaker reading made
    // by dropping one of the first keys should not displace it.
    if (!repeated && shorter && single.hits.size == 1 && count > hit.count &&
        raw[0] != word[0] && raw[1] != word[1] && support(hit.id) == 0L) return false
    val veto = duplicate || weak || single.hits.any { alternative ->
        val length = dictionary.characterCount(alternative.id)
        val context = support(alternative.id)
        context > evidence || repeated && length < raw.length &&
            (!longContext || evidence == 0L && alternative.count >= count) ||
            !longContext && evidence == 0L && 8L * alternative.count >= count ||
            length > raw.length && evidence < 10 && (!longContext || 4L * alternative.count >= count)
    }
    if (!veto || expired()) return duplicate
    if ((!repeated || swap) &&
        preferredContinuation(history, counts, id, single, expired, requireUnique = !swap && !longContext)) {
        // A transposition is one operation even if it also looks like a repeated letter.
        if (swap || longContext) return false
        val cost = alignment(TypedLexicon.key(word))
        if (single.hits.all {
            val rival = TypedLexicon.key(dictionary.word(it.id))
            !expired() && rival.all { c -> c in 'а'..'я' } && cost < alignment(rival)
        }) return false
    }
    return duplicate || !expired()
}

/** Reuse the complete one-edit neighborhood already evaluated by measuredSubstitution. */
internal fun RussianCorrectionRanker.extraTap(
    raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
    single: RupPrefixSearch.Result, expired: () -> Boolean,
): String? {
    if (!single.complete || single.hits.size >= 24 || expired()) return null
    val best = single.hits.maxByOrNull { it.count } ?: return null
    if (best.count < 2_000 || dictionary.characterCount(best.id) != raw.length - 1) return null
    val word = dictionary.word(best.id)
    val index = word.indices.firstOrNull { raw[it] != word[it] } ?: word.length
    if (index == 0 || raw[index] == raw[index - 1] || raw.removeRange(index, index + 1) != word) return null
    val last = dictionary.contextId(history.last()) ?: return null
    val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
    fun support(id: Int) = maxOf(context.correctionSupport(first, last, id),
        conversation?.correctionSupport(first, last, id) ?: 0L)
    val evidence = support(best.id)
    val adjacent = dictionary.adjacentKeys(raw[index], raw[index - 1]) == true ||
        (index < word.length && dictionary.adjacentKeys(raw[index], raw[index + 1]) == true)
    if (!adjacent && evidence < 8) return null
    if (evidence == 0L && (!dictionary.prefixIds(raw).isEmpty() || best.count < 3_000)) return null
    val margin = if (evidence >= 3) 4L else 10L
    if (single.hits.any { it.id != best.id && (margin * it.count > best.count || support(it.id) > 0) }) return null
    if (expired() || !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true) ||
        standalone?.repeatedlyObserved(word) != true ||
        taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == raw[i] } }) return null
    return word.takeUnless { expired() }
}
