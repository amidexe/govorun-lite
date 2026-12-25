package ru.govorun.keyboard.suggestions

internal fun RussianCorrectionRanker.alternativeKey(surface: String, expired: () -> Boolean): String? {
    val raw = TypedLexicon.key(surface)
    if (expired() || raw.length !in RussianTapCandidates.MIN..RussianTapCandidates.MAX ||
        surface.drop(1).any(Char::isUpperCase) || raw.any { it !in 'а'..'я' } ||
        !unlistedSpelling(raw)) return null
    return raw
}

internal fun RussianCorrectionRanker.manualAlternatives(surface: String, taps: List<List<TypedLexicon.TapOption>>,
    onlyCompletions: Boolean = false, expired: () -> Boolean): List<RussianTapCandidates.Alternative> {
    val raw = alternativeKey(surface, expired) ?: return emptyList()
    val cost = unknownWords.alignmentCost(raw, taps)
    val selected = if (onlyCompletions) emptyList() else
        tapCandidates.alternatives(raw, cost, expired).forManualSelection(surface)
    if (expired() || selected.size >= 2) return selected
    val more = tapCandidates.unfinished(raw, cost, expired)
    val existing = if (selected.isEmpty()) more else if (more.isEmpty()) selected else
        (selected + more).distinctBy { TypedLexicon.key(it.word) }.take(3)
    if (onlyCompletions || existing.size >= 2 || expired()) return existing
    // Keep both established readings and completions in place, including when reopening text.
    val extra = tapCandidates.extraManualReadings(raw, cost, expired).forManualSelection(surface)
    if (extra.isEmpty()) return existing
    return (existing + extra).distinctBy { TypedLexicon.key(it.word) }.take(3)
}

/** Manual only. Preserve the leading choices and all completions and phrase readings. */
internal fun RussianCorrectionRanker.mixedTapSuggestions(
    surface: String, taps: List<List<TypedLexicon.TapOption>>, words: List<String>, literalSlot: Boolean = false,
    expired: () -> Boolean,
): List<String> {
    if (words.any { ' ' in it || it.startsWith(surface, ignoreCase = true) }) return words
    // An editable literal occupies the left slot. Keep the leading suggestion
    // and compare the new reading with the last alternative actually visible.
    val slot = if (literalSlot) 1 else 2
    measuredReading(surface, taps, words, expired, slot)?.let { return words.take(slot) + it + words.drop(slot) }
    if (surface.length < 6) return words
    val raw = alternativeKey(surface, expired) ?: return words
    val alignment = unknownWords.alignmentCost(raw, taps)
    val candidate = dictionary.mixedTapOption(raw, alignment, words, expired) ?: return words
    if (words.any { it.equals(candidate, ignoreCase = true) }) return words
    if (words.size >= 3) {
        val count = dictionary.contextId(candidate)?.let(dictionary::frequency) ?: return words
        val incumbent = TypedLexicon.key(words[2])
        val existing = dictionary.contextId(incumbent)?.let(dictionary::frequency) ?: 0
        if (count < TypedLexicon.MIN_TWO_EDIT_COUNT || existing >= MIN_COMMON_TAP_COUNT ||
            incumbent.length > raw.length + 2 || incumbent.any { it !in 'а'..'я' }) return words
        // A common but more distant reading must not push out an infrequent inflection.
        if (alignment(incumbent) <= alignment(TypedLexicon.key(candidate))) return words
    }
    return words.take(2) + candidate + words.drop(2)
}

/** Re-read a whole token even when no touch history survives. This never supplies
 * evidence to the automatic Space decision and must not edit any letters. */
internal fun RussianCorrectionRanker.manualExactPair(
    surface: String, history: List<String>, cases: RussianCaseCompletions?,
    counts: RussianContextCounts? = null, expired: () -> Boolean,
): String? {
    if (surface.length !in 4..20 || surface.drop(1).any(Char::isUpperCase) || expired()) return null
    val raw = TypedLexicon.key(surface)
    if (raw.any { it !in 'а'..'я' }) return null
    val split = exactSpaceSplit(surface, history, expired) ?: spaceBackoff(surface, expired)
        ?: grammaticalSpaceSplit(surface, cases, expired) ?: prepositionSplit(surface, false, expired)
    val cut = if (split != null) {
        if (split.replace(" ", "") != surface || split.count { it == ' ' } != 1) return null
        split.indexOf(' ')
    } else {
        if (expired() || !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
        val verbCut = if (raw.length in 8..18 && boundaryGrammar != null)
            boundaries.manualVerbCut(raw, boundaryGrammar, expired) else null
        verbCut ?: attestedCut(raw, history, counts ?: return null, expired) ?: return null
    }
    if (expired() || cut !in 1 until surface.length) return null
    return surface.substring(0, cut) + " " + surface.substring(cut)
}

// A recorded pair can include a rare inflection. Do not require each word to
// pass the independent frequency gate used to commit a split on Space.
private fun RussianCorrectionRanker.attestedCut(
    raw: String, history: List<String>, counts: RussianContextCounts, expired: () -> Boolean,
): Int? {
    var winner: Int? = null
    for (cut in 1..raw.length - 2) {
        if (expired()) return null
        val first = dictionary.contextId(raw.substring(0, cut)) ?: continue
        val second = dictionary.contextId(raw.substring(cut)) ?: continue
        if (!counts.hasPair(first, second)) continue
        if (!dictionary.word(first).all(Char::isLowerCase) || !dictionary.word(second).all(Char::isLowerCase)) continue
        if (winner != null) return null
        if ((cut < 3 || raw.length - cut < 3) && !counts.hasLongContext(history + raw.substring(0, cut), second)) return null
        winner = cut
    }
    return winner
}

/** A missing space with up to one adjacent key error per side. Manual selection only. */
internal fun RussianCorrectionRanker.manualSpacePair(
    surface: String, counts: RussianContextCounts, history: List<String> = emptyList(), expired: () -> Boolean,
): String? {
    val raw = TypedLexicon.key(surface)
    if (raw.length !in 6..18 || raw.any { it !in 'а'..'я' } || surface.drop(1).any(Char::isUpperCase) ||
        expired() || !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    var winner: String? = null
    var best = 0
    var confirmedByContext = false
    for (cut in 1..raw.length - 2) {
        if (expired()) return null
        val left = raw.substring(0, cut)
        val first = if (cut == 1) listOfNotNull(dictionary.contextId(left))
            else tapCandidates.neighboringWords(left, dictionary, expired)
        if (first.isEmpty()) continue
        val right = raw.substring(cut)
        val second = tapCandidates.neighboringWords(right, dictionary, expired)
        for (a in first) for (b in second) {
            if (expired()) return null
            if (!counts.hasPair(a, b) && context.count(a, b) == 0 && (conversation?.count(a, b) ?: 0) == 0) continue
            val x = dictionary.word(a)
            val y = dictionary.word(b)
            val exactLeft = TypedLexicon.key(x) == left
            val exactRight = TypedLexicon.key(y) == right
            if (exactLeft && exactRight) return null
            if (!x.all(Char::isLowerCase) || !y.all(Char::isLowerCase) ||
                !dictionary.predictions.allows(x) || !dictionary.predictions.allows(y)) continue
            val contextual = history.isNotEmpty() && counts.hasLongContext(history + x, b)
            // Prefer a single missed key, breaking ties only with the preceding text.
            val oneEdit = exactLeft || exactRight
            val score = (if (oneEdit) 3 else 1) + (if (contextual) 1 else 0)
            if (score < best) continue
            // Reject tied or weak short readings without promoting more distant pairs.
            val short = raw.length < 7 || (oneEdit && minOf(left.length, right.length) < 4)
            val supported = !short || contextual || oneEdit && minOf(left.length, right.length) >= 2 &&
                frequentPair(a, b, counts)
            winner = if (score == best || !supported) null else "$x $y"
            best = score
            confirmedByContext = contextual
        }
    }
    val phrase = winner ?: return null
    if (expired()) return null
    // Use the ordinary spelling threshold from editedSpacePair when the preceding
    // word corroborates the entire phrase. Otherwise protect every literal hit.
    val single = search.find(raw, 1, 16, 8_000, expired)
    if (!single.complete || expired() || single.hits.any { !confirmedByContext || it.count >= 15 }) return null
    return phrase
}

/** A corrected stem may itself be a valid word. Its ending is a choice, never a space decision. */
internal fun RussianCorrectionRanker.correctedEnding(surface: String, candidate: String): String? {
    if (surface.length !in 7 until RussianTapCandidates.MAX || candidate.length != surface.length ||
        surface.equals(candidate, ignoreCase = true) || surface.drop(1).any(Char::isUpperCase)) return null
    val key = TypedLexicon.key(candidate)
    val raw = TypedLexicon.key(surface)
    if (key.length != raw.length || key.any { it !in 'а'..'я' }) return null
    if (raw.indices.any { raw[it] != key[it] && dictionary.adjacentKeys(raw[it], key[it]) != true }) return null
    val id = dictionary.contextId(key) ?: return null
    val minimum = maxOf(15, dictionary.frequency(id) / 4)
    return dictionary.complete(key, 1, { word ->
        word.length == key.length + 1 && word.all(Char::isLowerCase) &&
            dictionary.hasAlternativeFrequency(word, minimum)
    }).firstOrNull()
}

/** Last resort for an empty strip, independent of the Space decision. Reuse
 * the same prefix/suffix lookups for two full words and recorded triples. */
internal fun RussianCorrectionRanker.manualEmptyStripSplit(
    surface: String, counts: RussianContextCounts?, cases: RussianCaseCompletions?, expired: () -> Boolean,
): String? {
    if (surface.length !in 7..20 || expired() || surface.drop(1).any(Char::isUpperCase)) return null
    val raw = TypedLexicon.key(surface)
    if (raw.length != surface.length || raw.any { it !in 'а'..'я' } ||
        !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    fun id(text: String): Int? {
        val id = dictionary.contextId(text) ?: return null
        return id.takeIf { dictionary.word(it).all(Char::isLowerCase) && dictionary.predictions.allows(text) }
    }
    fun properName(text: String) = dictionary.contextId(text)?.let {
        dictionary.word(it).first().isUpperCase()
    } == true
    fun linked(a: Int, b: Int) = counts?.hasPair(a, b) == true ||
        context.count(a, b) > 0 || (conversation?.count(a, b) ?: 0) > 0

    // Resolve each suffix at most once. Middle words are probed only for viable outer words.
    val tails = IntArray(raw.length) { -2 }
    fun suffix(at: Int): Int {
        if (tails[at] == -2) tails[at] = id(raw.substring(at)) ?: -1
        return tails[at]
    }
    var winner: String? = null
    var pairCut: Int? = null
    var agrees = false
    var ambiguousPair = false
    var strongPair = false
    for (i in 1..raw.lastIndex) {
        if (expired()) return null
        val left = raw.substring(0, i)
        val a = id(left) ?: continue
        val tail = suffix(i)
        if (tail >= 0) {
            // The regular pair path already handled recorded combinations.
            if (linked(a, tail)) return null
            val frequency = minOf(dictionary.frequency(a), dictionary.frequency(tail))
            if (frequency >= 15) strongPair = true
            if (pairCut != null) ambiguousPair = true
            pairCut = i
            val shortest = minOf(i, raw.length - i)
            // Either word order is possible. Without agreement evidence require
            // two substantial, independently common words.
            agrees = cases?.modifierAgreesWithNoun(tail, a) == true ||
                cases?.modifierAgreesWithNoun(a, tail) == true ||
                boundaryGrammar?.subjectAgreesWithVerb(a, tail) == true ||
                boundaryGrammar?.subjectAgreesWithVerb(tail, a) == true
            if (shortest < 4 || !agrees && (shortest < 6 || frequency < 30)) ambiguousPair = true
            if (strongPair && ambiguousPair) return null
        }
        for (j in i + 1..raw.lastIndex) {
            if (expired()) return null
            val c = suffix(j)
            if (c < 0) continue
            val middle = raw.substring(i, j)
            val b = id(middle) ?: continue
            val triple = context.count(a, c, b) > 0 || (conversation?.count(a, c, b) ?: 0) > 0 ||
                counts?.hasLongContext(listOf(left, middle), c) == true
            // A short word can attach to either neighbour and produce another
            // dictionary word. Keep the existing three-word decision in that case.
            val firstLink = !triple && linked(a, b)
            val secondLink = !triple && linked(b, c)
            if (triple || firstLink || secondLink) ambiguousPair = true
            if (!triple && (!firstLink || !secondLink ||
                    minOf(dictionary.frequency(a), dictionary.frequency(b), dictionary.frequency(c)) < 15)) continue
            // Two independent pairs are weak evidence for splitting a name.
            // A complete recorded phrase can still win over a coincidental name.
            if (!triple && (properName(raw.substring(0, j)) || properName(raw.substring(i)))) continue
            if (cases?.incompatibleAfterPreposition(left, middle, allGovernedCases = true) == true ||
                cases?.incompatibleAfterPreposition(middle, raw.substring(j), allGovernedCases = true) == true) continue
            if (winner != null) return null
            winner = surface.substring(0, i) + " " + surface.substring(i, j) + " " + surface.substring(j)
        }
    }
    if (expired()) return null
    if (winner != null) return winner.takeUnless { strongPair }
    val cut = pairCut ?: return null
    if (ambiguousPair || !agrees && boundaries.productiveCompoundHead(raw.take(cut), expired) || expired()) return null
    return surface.substring(0, cut) + " " + surface.substring(cut)
}

/** The committed reading keeps priority. A competing boundary is a choice only. */
internal fun RussianCorrectionRanker.manualBoundaries(
    prefix: String, history: List<String>, cases: RussianCaseCompletions?, counts: RussianContextCounts?,
    selected: String?, allowed: (String) -> Boolean, expired: () -> Boolean,
): ManualBoundaries {
    val existing = selected?.takeIf { ' ' in it }
    val literal = if (existing == null) manualExactPair(prefix, history, cases, counts, expired)?.takeIf(allowed) else null
    val slip = if ((existing ?: literal)?.length != prefix.length)
        readMistypedSpace(prefix, history, counts, expired)?.takeIf { allowed(it.text) } else null
    val exact = literal ?: slip?.text?.takeIf { existing == null && !slip.needsChoice }
    val edited = if (existing == null && exact == null && counts != null && !expired())
        manualSpacePair(prefix, counts, history, expired)?.takeIf(allowed) else null
    return ManualBoundaries(exact, edited ?: slip?.text?.takeUnless { it == exact || it == existing })
}

internal data class ManualBoundaries(val exact: String?, val alternate: String?)

/** Reuse the spelling and boundary results, without a second search.
 * Only the displayed choices change. The delimiter decision is independent. */
internal fun RussianCorrectionRanker.prefixReading(
    raw: String, history: List<String>, completions: List<String>, boundary: String?,
    spelling: String?, counts: RussianContextCounts?,
): String? {
    if (raw.length !in 3..5 || raw.any { it !in 'а'..'я' }) return null
    val word = boundary ?: spelling ?: return null
    if (!word.all { it in 'а'..'я' || it == 'ё' } || !dictionary.predictions.allows(word)) return null
    val key = TypedLexicon.key(word)
    val at = raw.indices.firstOrNull { it >= key.length || raw[it] != key[it] } ?: return null
    val neighbor = key.length == raw.length && boundary != null &&
        dictionary.adjacentKeys(raw[at], key[at]) == true && raw.regionMatches(at + 1, key, at + 1, raw.lastIndex - at)
    val gap = key.length == raw.length + 1 && raw.regionMatches(at, key, at + 1, raw.length - at)
    if (!neighbor && !gap) return null
    val id = dictionary.contextId(word) ?: return null
    val frequency = dictionary.frequency(id)
    val last = history.lastOrNull()?.let(dictionary::contextId)
    if (!neighbor && frequency < TypedLexicon.MIN_TWO_EDIT_COUNT && counts?.hasLongContext(history, id) != true &&
        (last == null || counts?.hasPair(last, id) != true)) return null
    var literal = 0
    for (completion in completions) {
        if (completion.length <= raw.length || !TypedLexicon.key(completion).startsWith(raw)) continue
        val candidate = dictionary.contextId(completion) ?: return null
        val count = dictionary.frequency(candidate)
        if (count >= frequency) return null
        if (++literal == 3) {
            // Keep a one-tap completion. For a common inflection, only consider
            // an omission if more than a whole word would remain to be typed.
            val remaining = completion.length - raw.length
            if (remaining == 1 || count >= MIN_NEIGHBOR_FREQUENCY && (neighbor || remaining <= key.length)) return null
            if (last != null && (counts?.hasPair(last, candidate) == true || context.count(last, candidate) > 0 ||
                    (conversation?.count(last, candidate) ?: 0) > 0 || counts?.hasLongContext(history, candidate) == true)) return null
            break
        }
    }
    return word.takeIf { literal >= 2 }
}
