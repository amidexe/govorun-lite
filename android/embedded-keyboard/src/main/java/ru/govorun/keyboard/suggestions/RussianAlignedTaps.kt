// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

private const val MIN_LEAD = 18

private data class ScoredWord(val word: String, val key: String, val frequency: Int, val score: Double,
    var edits: Int = Int.MAX_VALUE, var selectableEdits: Int = Int.MAX_VALUE)

/** Compare alignments of the same touches, including one extra or missing letter, on a common scale. */
internal fun RussianTapCandidates.aligned(raw: String, cost: RussianTapAlignment, nearest: List<RupPrefixSearch.Hit>, expired: () -> Boolean): String? {
    if (raw.length !in RussianTapCandidates.ALIGNED_LENGTHS || raw.any { it !in 'а'..'я' }) return null
    val candidates = HashMap<Int, ScoredWord>()
    fun candidate(id: Int): ScoredWord? {
        candidates[id]?.let { return it }
        val frequency = table.frequency(id)
        if (frequency < 15) return null
        val surface = table.word(id)
        val key = TypedLexicon.key(surface)
        if (key.any { it !in 'а'..'я' }) return null
        return ScoredWord(surface, key, frequency, score(frequency, cost(key))).also { candidates[id] = it }
    }
    // A dictionary spelling with fewer edits may still require an implausibly distant tap.
    for (hit in nearest) candidate(hit.id)?.let { it.edits = hit.distance }
    fun collect(spelling: String, skip: Int = -1, missing: Int = -1, extraSupported: Boolean = true): Boolean {
        val length = spelling.length + if (missing < 0) 0 else 1
        if (length !in RussianTapCandidates.MIN..RussianTapCandidates.MAX) return true
        val budget = minOf(6, (spelling.length + 1) / 2)
        return visitNeighbors(spelling, expired, missing) { id ->
            val edits = neighboringEdits(spelling, id, budget + 1, missing)
            if (edits < 0) return@visitNeighbors
            val item = candidate(id) ?: return@visitNeighbors
            item.edits = minOf(item.edits, edits)
            // A gap plus several displaced letters needs a longer trace than a same-length slip.
            val enoughEvidence = edits == 1 || (length == raw.length || minOf(length, raw.length) >= 6) && extraSupported
            if (enoughEvidence && edits < item.selectableEdits && edits in 1..budget && spelling.length - edits >= 3 &&
                item.frequency >= 150 && item.word.all(Char::isLowerCase) &&
                supportedAlignment(raw, item.key, skip, missing, cost)) item.selectableEdits = edits
        }
    }
    if (!collect(raw)) return null
    for (i in raw.indices) {
        val evidence = extraEvidence(raw, i, cost)
        if (evidence != ExtraEvidence.NONE &&
            !collect(raw.removeRange(i, i + 1), skip = i, extraSupported = evidence == ExtraEvidence.SUPPORTED)) return null
    }
    for (i in 0..raw.length) if (!collect(raw, missing = i)) return null
    val winner = candidates.values.asSequence().filter { it.selectableEdits != Int.MAX_VALUE }
        .maxByOrNull { it.score } ?: return null
    if (winner.selectableEdits > winner.edits || candidates.values.any { competes(it, winner, raw.length) } || expired()) return null
    return winner.word
}

private fun RussianTapCandidates.competes(other: ScoredWord, winner: ScoredWord, length: Int): Boolean {
    if (other.key == winner.key || other.edits > winner.selectableEdits + 1) return false
    if (other.score >= winner.score - MIN_LEAD) return true
    // Equal frame-by-frame evidence, or an unobserved final letter, leaves the language prior to decide.
    val equallySupported = other.key.length == winner.key.length && other.selectableEdits == winner.selectableEdits
    val unobservedEnding = winner.key.length == length && other.key.length == length + 1 &&
        other.key.startsWith(winner.key)
    return (equallySupported || unobservedEnding) &&
        score(winner.frequency, 0) - score(other.frequency, 0) < MIN_LEAD
}

/** A lateral slip fits a central tap. A change of row needs measured contact near the intended key. */
private fun RussianTapCandidates.supportedAlignment(raw: String, word: String, skip: Int, missing: Int, cost: RussianTapAlignment): Boolean {
    val length = if (skip < 0) raw.length else raw.length - 1
    for (i in 0 until length) {
        val at = if (skip in 0..i) i + 1 else i
        val letter = word[if (missing in 0..i) i + 1 else i]
        if (raw[at] == letter) continue
        val from = raw[at] - 'а'
        if (!horizontalLetter(from, letter - 'а') && !cost.favors(at, letter)) return false
    }
    return true
}

private enum class ExtraEvidence { NONE, ADJACENT, SUPPORTED }

/** Multiple slips require a repeated key or contact near the adjoining key before we drop a tap. */
private fun RussianTapCandidates.extraEvidence(raw: String, at: Int, cost: RussianTapAlignment): ExtraEvidence {
    val ch = raw[at]
    if (at > 0 && raw[at - 1] == ch) return ExtraEvidence.NONE // Removing either copy gives the same spelling.
    var adjacent = false
    var nearEdge = false
    for (i in maxOf(0, at - 2)..minOf(raw.lastIndex, at + 2)) {
        if (i == at) continue
        if (raw[i] == ch) return ExtraEvidence.SUPPORTED
        if (kotlin.math.abs(at - i) != 1) continue
        if (adjacentLetter(ch, raw[i] - 'а')) adjacent = true
        if (cost.favors(at, raw[i])) nearEdge = true
    }
    return when {
        !adjacent -> ExtraEvidence.NONE
        nearEdge -> ExtraEvidence.SUPPORTED
        else -> ExtraEvidence.ADJACENT
    }
}
