// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

/** A rare inflection is still a valid continuation, even with Space completion off. */
internal fun TypedLexicon.competingStem(surface: String): IntRange? {
    if (surface.length < 4) return null
    val first = surface.first().lowercaseChar()
    if (first !in 'а'..'я' && first != 'ё') return null
    for (i in 1 until surface.length) if (surface[i] !in 'а'..'я' && surface[i] != 'ё') return null
    val ids = prefixIds(surface)
    if (ids.isEmpty()) return null
    val listed = contextId(surface)
    if (listed != null && (frequency(listed) > 8 || ids.first == ids.last)) return null
    return ids
}

/** Use the same context for both readings. Count every continuation of the typed letters. */
internal fun RussianCorrectionRanker.chooseForStem(
    raw: String, ids: IntRange, history: List<String>, counts: RussianContextCounts?,
    proposed: String?, measured: Boolean, cases: RussianCaseCompletions? = null, cancelled: () -> Boolean,
): String? {
    if (counts == null || history.isEmpty() || cancelled()) return null
    val spelling = proposed?.let(dictionary::contextId)
    if (proposed != null && (spelling == null || spelling in ids)) return null
    val requirePhrase = if (spelling == null) {
        if (!measured || raw.length > 14 || raw.any { it !in 'а'..'я' } ||
            !absentFromLexicon(raw, verifyFragments = true, protectPlaces = true)) return null
        // A form observed in the corpus needs more context. Never override reference spellings.
        val prior = standalone?.spellingPrior(raw) ?: return null
        if (prior.reference != 0) return null
        prior.corpus > 0 || prior.conversation > 0
    } else false
    val stems = counts.evidence(history, ids, includeSkip = false)
    val context = counts.evidence(history, 0 until dictionary.size, includeSkip = false)
    fun supportDepth(id: Int): Int {
        for (depth in 2 downTo 0) {
            val row = stems[depth]
            val literal = row?.prefixTotal ?: 0
            val hits = context[depth]?.count(id) ?: 0
            if (literal == 0 && hits == 0) continue
            if (hits <= literal || requirePhrase && depth == 0) return -1
            // A common word after the same single token is weak evidence against
            // an attested inflection that needs just its last letter.
            if (depth == 0 && row != null && (row.from until row.to).any {
                    dictionary.word(row.word(it)).length == raw.length + 1
                }) return -1
            if (spelling == null && (depth == 0 && hits < 2 || hits < 4L * literal)) return -1
            return depth
        }
        return -1
    }
    if (spelling != null) {
        if (supportDepth(spelling) >= 0) return proposed
        // Only break complete data silence. Never overrule an observed phrase or
        // guess about a large family of inflections by checking a truncated list.
        if (cases == null || ids.last - ids.first >= 64 ||
            (0..2).any { stems[it] != null || (context[it]?.count(spelling) ?: 0) > 0 }) return null
        val modifier = dictionary.contextId(history.last()) ?: return null
        val allowed = cases.expected(history)?.allowed ?: return null
        return proposed.takeIf { cases.modifierAgreesWithNoun(modifier, spelling, allowed) &&
            ids.none { cases.modifierAgreesWithNoun(modifier, it, allowed) } }
    }

    if (context.all { it == null }) return null
    val letters = raw.toCharArray()
    var winner: String? = null
    var bestDepth = -1
    var best = 0
    var runnerUp = 0
    fun consider() {
        val word = String(letters)
        val id = dictionary.id(word) ?: return
        val depth = supportDepth(id)
        if (depth < 0 || depth < bestDepth || !dictionary.predictions.allows(word)) return
        val hits = context[depth]?.count(id) ?: return
        if (depth > bestDepth || hits > best) {
            runnerUp = if (depth > bestDepth) 0 else best
            bestDepth = depth
            best = hits
            winner = word
        } else if (winner != word && hits > runnerUp) runnerUp = hits
    }
    for (index in letters.indices) {
        if (cancelled()) return null
        if (index > 0 && raw[index - 1] != raw[index]) {
            letters[index - 1] = raw[index]
            letters[index] = raw[index - 1]
            consider()
            letters[index - 1] = raw[index - 1]
        }
        for (direction in -1..1 step 2) {
            letters[index] = dictionary.horizontalNeighbor(raw[index], direction) ?: continue
            consider()
        }
        letters[index] = raw[index]
    }
    return winner.takeIf { best >= 4L * runnerUp }
}

/** A missing internal letter is different from a user simply stopping early. */
internal fun TypedLexicon.confirmShortOmission(
    raw: String, word: String?, history: List<String>, counts: RussianContextCounts?,
): Boolean {
    if (counts == null || word == null || raw.length != 3 || word.length != 4 ||
        history.size < 2 || raw.any { it !in 'а'..'я' } || contextId(raw) != null) return false
    val gap = raw.indices.firstOrNull { raw[it] != word[it] } ?: return false
    if (gap == 0 || !raw.regionMatches(gap, word, gap + 1, raw.length - gap)) return false
    val id = contextId(word) ?: return false
    val ids = prefixIds(raw)
    if (ids.isEmpty() || id in ids) return false
    val matches = counts.evidence(history, id..id, includeSkip = false)
    if (matches[1] == null && matches[2] == null || (matches[0]?.prefixTotal ?: 0) < 2) return false
    return counts.evidence(history, ids, includeSkip = false).all { it == null }
}

/** Optional completion must agree across both a phrase and the most recent word. */
internal fun TypedLexicon.phraseCompletion(
    prefix: String, history: List<String>, counts: RussianContextCounts?,
): String? {
    if (prefix.length < 4 || history.size < 2 || counts == null) return null
    val ids = competingStem(prefix) ?: return null
    val evidence = counts.evidence(history, ids, includeSkip = false)
    val phrase = evidence[2] ?: evidence[1] ?: return null
    val recent = evidence[0] ?: return null
    val id = phrase.mostFrequentIds(1).first()
    if (id < 0) return null
    val recentHits = recent.count(id)
    val phraseHits = phrase.count(id)
    if (recentHits < 2 || 2L * recentHits < recent.prefixTotal ||
        10L * phraseHits < 9L * phrase.prefixTotal || evidence[2] == null && phraseHits < 2) return null
    return word(id).takeIf { it.startsWith(prefix) && it.length > prefix.length }
}
