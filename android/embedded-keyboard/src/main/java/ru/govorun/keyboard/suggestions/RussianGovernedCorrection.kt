// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

private const val MAX_RARE_FORM_FREQUENCY = 500
private const val MIN_PAIR_OBSERVATIONS = 8
private const val MIN_PAIR_ADVANTAGE = 4L
private const val MIN_FREQUENCY_ADVANTAGE = 16L

internal fun CorrectionData.canReviewRareWord(prefix: String, id: Int?, previous: String?): Boolean =
    previous != null && id != null && prefix.length in 4..7 &&
        (lexicon?.frequency(id) ?: Int.MAX_VALUE) <= MAX_RARE_FORM_FREQUENCY

/** When the user is still typing, longer completions normally win. Keep an
 * already selected correction visible only when both corpora support it and
 * the literal has no context match. This does not propose a new spelling. */
internal fun RussianCorrectionRanker.confirmNeighbor(
    raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>, proposed: String?,
    cases: RussianCaseCompletions?, counts: RussianContextCounts?, cancelled: () -> Boolean,
): String? {
    if (history.isEmpty() || raw.length !in 4..7 || raw.length != taps.size || cases == null || counts == null) return null
    if (RussianCaseGovernment.prepositionCase(history.last()) != 0)
        return governedNeighbor(raw, history, taps, proposed, cases, counts, cancelled)
    if (proposed == null || proposed.length != raw.length || proposed == raw || cancelled()) return null
    val source = dictionary.contextId(raw) ?: return null
    val n = dictionary.frequency(source)
    if (n > MAX_RARE_FORM_FREQUENCY || raw.any { it !in 'а'..'я' } ||
        !proposed.all(Char::isLowerCase) || literalForms?.protects(raw) != false ||
        literalForms.isCaseMarked(raw) || cases.isPlaceOnly(source)) return null
    val before = dictionary.contextId(history.last()) ?: return null
    val id = dictionary.contextId(proposed) ?: return null
    if (dictionary.frequency(id) < maxOf(MIN_NEIGHBOR_FREQUENCY.toLong(), n * MIN_FREQUENCY_ADVANTAGE) ||
        counts.pairCount(before, id) < MIN_PAIR_OBSERVATIONS || context.count(before, id) < MIN_PAIR_OBSERVATIONS ||
        counts.hasPair(before, source) || context.count(before, source) != 0 ||
        (conversation?.count(before, source) ?: 0) != 0) return null
    val key = raw.indices.singleOrNull { raw[it] != proposed[it] } ?: return null
    if (dictionary.adjacentKeys(raw[key], proposed[key]) != true ||
        taps[key].none { it.letter.lowercaseChar() == proposed[key] && it.distanceSquared <= 1.25f }) return null
    val stem = dictionary.prefixIds(raw)
    if (stem.isEmpty() || counts.evidence(history, stem, includeSkip = false).any { it != null }) return null
    return proposed.takeUnless { cancelled() }
}

/** Only compare literal and measured candidates when the preposition rules out the
 * current spelling. A rare but grammatical inflection keeps its normal priority. */
internal fun RussianCorrectionRanker.governedNeighbor(
    raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>, proposed: String?,
    cases: RussianCaseCompletions?, counts: RussianContextCounts?, cancelled: () -> Boolean,
): String? {
    if (history.isEmpty() || raw.length !in 4..7 || raw.length != taps.size || cases == null || counts == null) return null
    val previous = history.last()
    if (RussianCaseGovernment.prepositionCase(previous) == 0 || raw.any { it !in 'а'..'я' } || cancelled()) return null
    val before = dictionary.contextId(previous) ?: return null
    val source = dictionary.contextId(raw)
    val incumbent = if (source != null) raw else proposed ?: return null
    if (incumbent.length != raw.length ||
        !cases.incompatibleAfterPreposition(previous, incumbent, allGovernedCases = true)) return null
    val anchor = dictionary.contextId(incumbent) ?: return null
    val frequency = dictionary.frequency(anchor)
    if (frequency > MAX_RARE_FORM_FREQUENCY || !incumbent.all(Char::isLowerCase) ||
        context.count(before, anchor) > 0 || (conversation?.count(before, anchor) ?: 0) > 0 ||
        counts.hasPair(before, anchor) || cases.isPlaceOnly(anchor) ||
        literalForms?.protects(raw) != false || literalForms.isCaseMarked(raw)) return null
    if (source == null && (!unlistedSpelling(raw, verifyFragments = true, protectPlaces = true) ||
        raw.indices.count { raw[it] != incumbent[it] } != 1)) return null
    if (taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == raw[i] } }) return null

    // A verified literal can be one key off. If the first one-key correction
    // is ungrammatical, consider a second tap shifted in the same direction.
    val drift = if (source == null) {
        val i = raw.indices.first { raw[it] != incumbent[it] }
        if (taps[i].none { it.letter.lowercaseChar() == incumbent[i] && it.distanceSquared <= 1.25f }) return null
        dictionary.horizontalNeighborDirection(raw[i], incumbent[i]) ?: return null
    } else null
    // A longer matching continuation is evidence the user may still be typing.
    val stem = dictionary.prefixIds(raw)
    if (!stem.isEmpty() && counts.evidence(history, stem, includeSkip = false).any { it != null }) return null
    val evidence = counts.evidence(history, 0 until dictionary.size, includeSkip = false)
    val pairs = evidence.first() ?: return null
    val letters = incumbent.toCharArray()
    var best = 0
    var next = 0
    var winner = -1
    for (i in raw.indices) {
        if (cancelled()) return null
        if (raw[i] != incumbent[i]) continue
        for (tap in taps[i]) {
            if (tap.distanceSquared > 1.25f) continue
            val alt = tap.letter.lowercaseChar()
            if (alt == raw[i] || dictionary.adjacentKeys(raw[i], alt) != true) continue
            if (drift != null && dictionary.horizontalNeighborDirection(raw[i], alt) != drift) continue
            letters[i] = alt
            val id = dictionary.contextId(String(letters))
            letters[i] = raw[i]
            if (id == null || id == winner || !cases.prepositionGoverns(before, id)) continue
            val support = pairs.count(id)
            // Do not overrule a competing word attested in the longer phrase.
            if (support < MIN_PAIR_OBSERVATIONS && (1..2).any { (evidence[it]?.count(id) ?: 0) > 0 }) return null
            if (support > best) {
                next = best
                best = support
                winner = id
            } else next = maxOf(next, support)
        }
    }
    if (best < MIN_PAIR_OBSERVATIONS || best < MIN_PAIR_ADVANTAGE * next || cancelled()) return null
    val candidate = dictionary.word(winner)
    if (proposed != null && source != null && proposed != candidate) return null
    val n = dictionary.frequency(winner)
    if (n < MIN_NEIGHBOR_FREQUENCY || n < MIN_FREQUENCY_ADVANTAGE * frequency || !candidate.all(Char::isLowerCase) ||
        !dictionary.predictions.allows(candidate) || literalForms.isCaseMarked(candidate) ||
        standalone?.repeatedlyObserved(candidate) != true || tables.evidence(candidate, winner) and 1 == 0) return null
    return candidate.takeUnless { cancelled() }
}
