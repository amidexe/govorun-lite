// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

private const val MAX_SPARSE_FREQUENCY = 32
private const val MIN_COMMON_PART = 10_000
private const val MIN_COMMON_NEIGHBOR = 50_000

/** A rare dictionary entry may be two common words with an omitted space or
 * one measured key away from a much more frequent word. Never remove the
 * literal. Only independent phrase evidence can authorize a replacement. */
internal fun RussianCorrectionRanker.shortReading(
    raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>, afterComma: Boolean,
    cases: RussianCaseCompletions?, counts: RussianContextCounts?, cancelled: () -> Boolean,
): ShortNeighborChoice? {
    if (raw.length !in 3..5 || raw.length != taps.size || history.isEmpty() || cases == null || counts == null ||
        cancelled() || raw.any { it !in 'а'..'я' }) return null
    val original = dictionary.contextId(raw) ?: return null
    val frequency = dictionary.frequency(original)
    if (frequency > MAX_SPARSE_FREQUENCY || !dictionary.predictions.allows(raw) || literalForms?.protects(raw) != false) return null
    val previous = history.last()
    val before = if (afterComma) null else dictionary.contextId(previous) ?: return null
    if (before != null && (counts.hasPair(before, original) || context.count(before, original) != 0 ||
            (conversation?.count(before, original) ?: 0) > 0 || counts.hasLongContext(history, original) ||
            cases.requestedNamePart(previous) != null)) return null
    if (taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == raw[i] } }) return null
    val proper = literalForms.isCaseMarked(raw) || cases.isUnambiguousGivenName(original) ||
        cases.isPlaceOnly(original) || dictionary.word(original).first().isUpperCase()
    val split = frequentShortPair(raw, before, counts, cases, cancelled)
    if (split?.automatic == true && !proper) return split
    val neighbor = frequentShortNeighbor(raw, taps, before, counts, cases, cancelled)
    if (cancelled()) return null
    val choice = if (neighbor?.automatic == true) neighbor else split ?: neighbor ?: return null
    return if (proper && choice.automatic) choice.copy(automatic = false) else choice
}

private fun RussianCorrectionRanker.frequentShortPair(
    raw: String, before: Int?, counts: RussianContextCounts, cases: RussianCaseCompletions, cancelled: () -> Boolean,
): ShortNeighborChoice? {
    var found: ShortNeighborChoice? = null
    for (cut in 1 until raw.length) {
        if (cancelled()) return null
        val left = raw.substring(0, cut)
        val a = dictionary.id(left) ?: continue
        if (dictionary.frequency(a) < MIN_COMMON_PART || dictionary.word(a) != left) continue
        val right = raw.substring(cut)
        val b = dictionary.id(right) ?: continue
        if (dictionary.frequency(b) < MIN_COMMON_PART || dictionary.word(b) != right) continue
        val written = context.count(a, b)
        val spoken = conversation?.count(a, b) ?: 0
        if (written == 0 && spoken == 0 && counts.pairCount(a, b) < 8) continue
        if (!dictionary.predictions.allows(left) || !dictionary.predictions.allows(right) ||
            cases.incompatibleAfterPreposition(left, right, allGovernedCases = true)) continue
        if (found != null) return null
        found = ShortNeighborChoice("$left $right", written >= 1_000 && spoken >= 8 &&
            left.length >= 2 && right.length >= 2 && (before == null || counts.pairCount(before, a) >= 8))
    }
    return found
}

private fun RussianCorrectionRanker.frequentShortNeighbor(
    raw: String, taps: List<List<TypedLexicon.TapOption>>, before: Int?,
    counts: RussianContextCounts, cases: RussianCaseCompletions, cancelled: () -> Boolean,
): ShortNeighborChoice? {
    var winner = -1
    var best = 0
    var next = 0
    val chars = raw.toCharArray()
    for (i in raw.indices) {
        if (cancelled()) return null
        val pressed = taps[i].first { it.letter.lowercaseChar() == raw[i] }
        for (tap in taps[i]) {
            val alt = tap.letter.lowercaseChar()
            if (tap.distanceSquared > 1.25f || alt == raw[i] || dictionary.adjacentKeys(raw[i], alt) != true ||
                pressed.distanceSquared > .09f && tap.distanceSquared - pressed.distanceSquared > .65f) continue
            chars[i] = alt
            val candidate = String(chars)
            chars[i] = raw[i]
            val id = dictionary.contextId(candidate) ?: continue
            if (id == winner) continue
            val n = dictionary.frequency(id)
            if (n > best) {
                next = best
                best = n
                winner = id
            } else next = maxOf(next, n)
        }
    }
    if (best < MIN_COMMON_NEIGHBOR || best < 4L * next || cancelled()) return null
    val word = dictionary.word(winner)
    if (before != null && cases.incompatibleAfterPreposition(dictionary.word(before), word, allGovernedCases = true)) return null
    if (!word.all(Char::isLowerCase) || !dictionary.predictions.allows(word) ||
        standalone?.repeatedlyObserved(word) != true || cases.isPlaceOnly(winner) ||
        cases.isUnambiguousGivenName(winner)) return null
    val support = if (before == null) 0 else
        maxOf(context.count(before, winner), conversation?.count(before, winner) ?: 0)
    val automatic = before != null && best >= 8L * next && support >= 32 &&
        counts.pairCount(before, winner) >= if (raw.length == 3) 32 else 8
    return ShortNeighborChoice(word, automatic)
}
