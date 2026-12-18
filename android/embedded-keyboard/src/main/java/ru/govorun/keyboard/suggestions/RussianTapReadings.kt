// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

/** Only consider displaced touches that could have landed on an immediate neighbour. */
private fun measured(raw: String, taps: List<List<TypedLexicon.TapOption>>) =
    taps.size == raw.length && raw.indices.all { i -> taps[i].any { it.letter.lowercaseChar() == raw[i] } }

/** A short burst has few surviving letters. Use the existing four-letter index for
 * triples, and exact dictionary lookups for pairs. Never enumerate general three-edit neighbours. */
private fun RussianCorrectionRanker.shortReading(raw: String, taps: List<List<TypedLexicon.TapOption>>,
    expired: () -> Boolean): String? {
    val letters = raw.toCharArray()
    var best: String? = null
    var bestCount = 0
    var runner = 0
    fun visit(i: Int, end: Int, width: Int) {
        if (i == end) {
            val word = String(letters)
            val id = (if (raw.length == 4) shortTaps.indexedWord(word) else dictionary.contextId(word)) ?: return
            val count = dictionary.frequency(id)
            // With a single anchor require a very common word. Two anchors allow rarer forms.
            if (count < (if (width == 3) 100_000 else 32) || dictionary.word(id) != word) return
            if (count > bestCount) { runner = bestCount; best = word; bestCount = count }
            else runner = maxOf(runner, count)
            return
        }
        for (tap in taps[i]) {
            val ch = tap.letter.lowercaseChar()
            if (ch == raw[i] || tap.distanceSquared > 1.25f || dictionary.adjacentKeys(raw[i], ch) != true) continue
            letters[i] = ch
            visit(i + 1, end, width)
        }
        letters[i] = raw[i]
    }
    for (width in 2..(if (raw.length == 4) 3 else 2)) {
        for (start in 0..raw.length - width) {
            if (expired()) return null
            visit(start, start + width, width)
        }
        if (best != null) break
    }
    return best?.takeIf { bestCount >= 4L * runner && !expired() }
}

/** A missing masculine past form must have both morphology evidence and multiple
 * independently listed inflections. The form filter alone can have false positives. */
private fun RussianCorrectionRanker.pastReading(raw: String, taps: List<List<TypedLexicon.TapOption>>,
    expired: () -> Boolean): String? {
    val forms = literalForms ?: return null
    val letters = raw.toCharArray()
    var best: String? = null
    for (i in 0 until raw.length - 1) {
        if (expired()) return null
        for (tap in taps[i]) {
            val ch = tap.letter.lowercaseChar()
            if (ch == raw[i] || tap.distanceSquared > 1.25f || dictionary.adjacentKeys(raw[i], ch) != true) continue
            letters[i] = ch
            val word = String(letters)
            letters[i] = raw[i]
            if (!forms.protects(word) || dictionary.contextId(word) != null) continue
            if ("аои".count { ending -> dictionary.contextId(word + ending) != null } < 2) continue
            if (best != null && best != word) return null
            best = word
        }
    }
    return best
}

internal fun RussianCorrectionRanker.measuredReading(surface: String, taps: List<List<TypedLexicon.TapOption>>,
    words: List<String>, expired: () -> Boolean, slot: Int = 2): String? {
    val short = surface.length in 4..5
    if (!short && (surface.length !in 6..14 || !surface.endsWith('л'))) return null
    if (taps.size != surface.length || surface.drop(1).any(Char::isUpperCase) || expired()) return null
    val raw = TypedLexicon.key(surface)
    if (raw.any { it !in 'а'..'я' } || !measured(raw, taps) ||
        !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    val option = (if (short) shortReading(raw, taps, expired) else pastReading(raw, taps, expired)) ?: return null
    if (expired() || words.any { it.equals(option, true) } || !dictionary.predictions.allows(option)) return null
    if (words.size > slot) {
        val incumbent = TypedLexicon.key(words[slot])
        if (incumbent.length > raw.length + 2 || incumbent.any { it !in 'а'..'я' }) return null
        val cost = unknownWords.alignmentCost(raw, taps)
        if (cost(incumbent) <= cost(option)) return null
    }
    return option
}

/** A distant single substitution needs both a strong recorded continuation and
 * the ordinary standalone decision. Never apply this to known words or to a partial search. */
internal fun RussianCorrectionRanker.contextualSubstitution(surface: String, history: List<String>,
    taps: List<List<TypedLexicon.TapOption>>, counts: RussianContextCounts?, expired: () -> Boolean): String? {
    if (counts == null || history.isEmpty() || surface.length !in 8..14 || !surface.all(Char::isLowerCase) ||
        taps.size != surface.length || expired()) return null
    val raw = TypedLexicon.key(surface)
    if (raw.any { it !in 'а'..'я' } || !measured(raw, taps) ||
        !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    val context = counts.evidence(history, 0 until dictionary.size, false)
    val pair = context[0] ?: return null
    val near = search.find(raw, 1, 24, 8_000, expired)
    if (!near.complete || near.hits.size >= 24 || expired()) return null
    val winner = near.hits.singleOrNull { pair.count(it.id) > 0 } ?: return null
    if (pair.count(winner.id) < 10 || winner.count < 250 ||
        near.hits.any { it != winner && (context[1]?.count(it.id) ?: 0) > 0 }) return null
    val word = dictionary.word(winner.id)
    if (word.length != raw.length || word.first() != raw.first() || word.last() != raw.last() ||
        !word.all(Char::isLowerCase) || raw.indices.count { word[it] != raw[it] } != 1 ||
        standalone?.repeatedlyObserved(word) != true || expired()) return null
    return word.takeIf { replacement(surface, emptyList(), emptyList(), true, taps, false, false, expired) == word && !expired() }
}

/** Keep an established automatic decision, but also offer a longer form when
 * an omitted internal key would match an attested two-word context. */
internal fun RussianCorrectionRanker.stripReadings(surface: String, taps: List<List<TypedLexicon.TapOption>>,
    words: List<String>, choice: String?, history: List<String>, literalSlot: Boolean,
    expired: () -> Boolean): List<String> {
    if (choice == null) return mixedTapSuggestions(surface, taps, words, literalSlot, expired)
    if (history.size < 2 || surface.length !in 6..13 || surface.length != choice.length ||
        taps.size != surface.length || words.any { ' ' in it || it.startsWith(surface, true) } || expired()) return words
    val raw = TypedLexicon.key(surface)
    val key = TypedLexicon.key(choice)
    if (key.length != raw.length || raw.indices.count { key[it] != raw[it] } != 1 ||
        !measured(raw, taps) || !unlistedSpelling(raw, true, true)) return words
    val counts = TypingCompletionData.readyContextRanker()?.counts ?: return words
    return withContextAlternative(history, counts, key, words, expired)
}

internal fun RussianCorrectionRanker.withContextAlternative(history: List<String>, counts: RussianContextCounts,
    key: String, words: List<String>, expired: () -> Boolean): List<String> {
    val evidence = counts.evidence(history, dictionary.prefixIds(key.take(1)), false)[1] ?: return words
    if (evidence.to - evidence.from > 256 || expired()) return words
    val current = dictionary.contextId(key) ?: return words
    var minimum = maxOf(2L, 4L * evidence.count(current))
    var best: String? = null
    for (index in evidence.from until evidence.to) {
        val count = evidence.countAt(index)
        if (count < minimum) continue
        val id = evidence.word(index)
        if (dictionary.characterCount(id) != key.length + 1) continue
        val term = dictionary.word(id)
        if (term.all(Char::isLowerCase) && dictionary.predictions.allows(term) && (1 until term.lastIndex).any { gap ->
            term.regionMatches(0, key, 0, gap) && term.regionMatches(gap + 1, key, gap, key.length - gap)
        }) {
            best = term
            minimum = count + 1L
        }
    }
    val alternative = best ?: return words
    if (expired() || words.any { it.equals(alternative, true) }) return words
    return listOf(alternative) + words
}
