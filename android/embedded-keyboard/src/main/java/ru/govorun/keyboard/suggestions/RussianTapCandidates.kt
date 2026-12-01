// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p

/** Positional postings contain only ids from the shared RUP. Built on the dictionary worker. */
internal class RussianTapCandidates(
    private val table: RupTable,
    adjacent: (Char, Char) -> Boolean?,
    horizontalNeighbor: (Char, Int) -> Char?,
) {
    private val letters = Array(32) { first ->
        (0 until 32).filter { first == it || adjacent('а' + first, 'а' + it) == true }.toIntArray()
    }
    private val adjacentMasks = IntArray(32) { first -> letters[first].fold(0) { bits, i -> bits or (1 shl i) } }
    private val horizontal = listOf(-1, 1).map { direction ->
        Array(32) { letter ->
            val neighbor = horizontalNeighbor('а' + letter, direction)
            if (neighbor == null) intArrayOf(letter) else intArrayOf(letter, neighbor - 'а')
        }
    }
    private val offsets = IntArray((MAX - MIN + 1) * 3 * PAIRS + 1)
    private val ids: IntArray

    init {
        eachAnchor { key, _ -> offsets[key + 1]++ }
        for (i in 1 until offsets.size) offsets[i] += offsets[i - 1]
        ids = IntArray(offsets.last())
        val cursors = offsets.copyOf()
        eachAnchor { key, id -> ids[cursors[key]++] = id }
    }

    private inline fun eachAnchor(put: (Int, Int) -> Unit) {
        for (id in 0 until table.size) {
            val n = table.russianLength(id)
            if (n !in MIN..MAX) continue
            for (slot in 0..2) {
                val i = position(n, slot)
                val a = table.russianLetter(id, i) - 'а'
                val b = table.russianLetter(id, i + 1) - 'а'
                if (a in 0..31 && b in 0..31) put(bucket(n, slot, a, b), id)
            }
        }
    }

    private data class Match(val word: String, val edits: Int, val count: Int)

    /** An extra edit beyond the winning budget can still expose a more likely rival. */
    fun neighboring(raw: String, expired: () -> Boolean): String? {
        val n = raw.length
        if (n !in MIN..MAX || raw.any { it !in 'а'..'я' }) return null
        val budget = minOf(6, (n + 1) / 2)
        val matches = mutableMapOf<String, Match>()
        val complete = visitAnchor(raw, letters, expired) { id ->
            val edits = neighboringEdits(raw, id, budget + 1)
            if (edits < 0) return@visitAnchor
            val surface = table.word(id)
            val word = TypedLexicon.key(surface)
            val count = if (surface.all(Char::isLowerCase)) table.frequency(id) else 0
            val previous = matches[word]
            if (previous == null || count > previous.count) matches[word] = Match(surface, edits, count)
        }
        if (!complete) return null
        val best = matches.values.minWithOrNull(compareBy<Match> { it.edits }.thenByDescending { it.count }) ?: return null
        if (best.edits !in 1..budget || best.count < 15) return null
        if (matches.values.any { it !== best && (it.edits == best.edits ||
                it.edits == best.edits + 1 && it.count >= best.count) }) return null
        return best.word
    }

    private data class ScoredWord(val word: String, val key: String, val frequency: Int, val score: Double,
        var edits: Int = Int.MAX_VALUE, var selectableEdits: Int = Int.MAX_VALUE)

    /** Compare alignments of the same touches, including one extra or missing letter, on a common scale. */
    fun aligned(raw: String, cost: RussianTapAlignment, nearest: List<RupPrefixSearch.Hit>, expired: () -> Boolean): String? {
        if (raw.length !in ALIGNED_LENGTHS || raw.any { it !in 'а'..'я' }) return null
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
            if (length !in MIN..MAX) return true
            val budget = minOf(6, (spelling.length + 1) / 2)
            return visitAnchor(spelling, letters, expired, missing) { id ->
                val edits = neighboringEdits(spelling, id, budget + 1, missing)
                if (edits < 0) return@visitAnchor
                val item = candidate(id) ?: return@visitAnchor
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

    private fun competes(other: ScoredWord, winner: ScoredWord, length: Int): Boolean {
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
    private fun supportedAlignment(raw: String, word: String, skip: Int, missing: Int, cost: RussianTapAlignment): Boolean {
        val length = if (skip < 0) raw.length else raw.length - 1
        for (i in 0 until length) {
            val at = if (skip in 0..i) i + 1 else i
            val letter = word[if (missing in 0..i) i + 1 else i]
            if (raw[at] == letter) continue
            val from = raw[at] - 'а'
            if (horizontal.none { it[from].last() == letter - 'а' } && !cost.favors(at, letter)) return false
        }
        return true
    }

    private enum class ExtraEvidence { NONE, ADJACENT, SUPPORTED }

    /** Multiple slips require a repeated key or contact near the adjoining key before we drop a tap. */
    private fun extraEvidence(raw: String, at: Int, cost: RussianTapAlignment): ExtraEvidence {
        val ch = raw[at]
        if (at > 0 && raw[at - 1] == ch) return ExtraEvidence.NONE // Removing either copy gives the same spelling.
        var adjacent = false
        var nearEdge = false
        for (i in maxOf(0, at - 2)..minOf(raw.lastIndex, at + 2)) {
            if (i == at) continue
            if (raw[i] == ch) return ExtraEvidence.SUPPORTED
            if (kotlin.math.abs(at - i) != 1) continue
            if (adjacentMasks[ch - 'а'] and (1 shl (raw[i] - 'а')) != 0) adjacent = true
            if (cost.favors(at, raw[i])) nearEdge = true
        }
        return when {
            !adjacent -> ExtraEvidence.NONE
            nearEdge -> ExtraEvidence.SUPPORTED
            else -> ExtraEvidence.ADJACENT
        }
    }

    private fun score(frequency: Int, distance: Int) = 2.4 * ln1p(frequency.toDouble()) - distance

    /** Several independent taps on the same side of their keys can destroy every exact anchor. */
    fun shifted(raw: String, expired: () -> Boolean): String? {
        val n = raw.length
        if (n !in MIN_SHIFTED..MAX || raw.any { it !in 'а'..'я' }) return null
        val budget = minOf(6, n / 2)
        var match: String? = null
        var bestFrequency = 0
        for (choices in horizontal) {
            if (!visitAnchor(raw, choices, expired) { id ->
                var edits = 0
                for (i in raw.indices) {
                    val letter = raw[i] - 'а'
                    val next = table.russianLetter(id, i) - 'а'
                    if (next == letter) continue
                    if (choices[letter].last() != next || ++edits > budget) return@visitAnchor
                }
                // A closer spelling or a second plausible spelling makes the direction ambiguous.
                if (edits < 3) return null
                val count = table.frequency(id)
                if (count < 15) return@visitAnchor
                val word = table.word(id)
                if (!word.all(Char::isLowerCase)) return@visitAnchor
                match?.let { if (TypedLexicon.key(it) != TypedLexicon.key(word)) return null }
                if (count > bestFrequency) {
                    match = word
                    bestFrequency = count
                }
            }) return null
        }
        return match
    }

    private inline fun visitAnchor(raw: String, choices: Array<IntArray>, expired: () -> Boolean,
        missing: Int = -1, visit: (Int) -> Unit): Boolean {
        val n = raw.length + if (missing < 0) 0 else 1
        var narrowest = -1
        var start = 0
        var smallest = Int.MAX_VALUE
        for (slot in 0..2) {
            val anchor = position(n, slot)
            if (missing == anchor || missing == anchor + 1) continue
            val pos = if (missing in 0 until anchor) anchor - 1 else anchor
            var size = 0
            for (a in choices[raw[pos] - 'а']) for (b in choices[raw[pos + 1] - 'а']) {
                val key = bucket(n, slot, a, b)
                size += offsets[key + 1] - offsets[key]
            }
            if (size < smallest) {
                narrowest = slot
                start = pos
                smallest = size
            }
        }
        var visited = 0
        for (a in choices[raw[start] - 'а']) for (b in choices[raw[start + 1] - 'а']) {
            val key = bucket(n, narrowest, a, b)
            for (index in offsets[key] until offsets[key + 1]) {
                if (visited++ and 63 == 0 && expired()) return false
                visit(ids[index])
            }
        }
        return !expired()
    }

    /** Compare dictionary spellings against every original touch, including the alternative of fewer edits. */
    fun threeMeasuredSlips(raw: String, taps: List<List<TypedLexicon.TapOption>>,
        expired: () -> Boolean, supported: (String) -> Boolean, nearer: () -> RupPrefixSearch.Result): String? {
        if (raw.length !in 5..14 || taps.size != raw.length) return null
        val costs = Array(raw.length) { FloatArray(32) { Float.POSITIVE_INFINITY } }
        for ((i, options) in taps.withIndex()) {
            val pressed = options.firstOrNull { it.letter.lowercaseChar() == raw[i] }?.distanceSquared ?: return null
            for (tap in options) {
                val letter = tap.letter.lowercaseChar() - 'а'
                if (letter in 0..31 && adjacentMasks[raw[i] - 'а'] and (1 shl letter) != 0) {
                    costs[i][letter] = (tap.distanceSquared - pressed).coerceAtLeast(0f)
                }
            }
        }
        var winner = -1
        var best = Double.NEGATIVE_INFINITY
        var second = Double.NEGATIVE_INFINITY
        var runner = -1
        var third = Double.NEGATIVE_INFINITY
        var winnerCost = Double.POSITIVE_INFINITY
        var winnerWorst = Float.POSITIVE_INFINITY
        val complete = visitAnchor(raw, letters, expired) { id ->
            var changes = 0
            var worst = 0f
            var cost = 0.0
            for (i in raw.indices) {
                val ch = table.russianLetter(id, i)
                if (ch == raw[i]) continue
                if (++changes > 3 || ch !in 'а'..'я') return@visitAnchor
                val extra = costs[i][ch - 'а']
                if (!extra.isFinite()) return@visitAnchor
                worst = maxOf(worst, extra)
                cost += extra
            }
            val score = .70 * ln1p(table.frequency(id).toDouble()) - 2.5 * cost - changes * .55
            if (score > best) {
                third = second
                second = best
                runner = winner
                best = score
                winner = if (changes == 3) id else -1
                winnerCost = cost
                winnerWorst = worst
            } else if (score > second) {
                third = second
                second = score
                runner = if (changes == 3) id else -1
            } else third = maxOf(third, score)
        }
        if (!complete || winner < 0) return null
        val directed = winnerWorst <= .65f || (winnerCost <= 1.95 && winnerWorst <= .85f)
        val margin = best - second
        val frequency = table.frequency(winner)
        // Five matching letters and a clear lead can also identify a less frequent inflection.
        // A short word with three centered misses leaves little evidence of the intended spelling.
        // If the only close rival has the same stem and differs just at the last tap,
        // prefer a clearly more frequent ending. Other stems and fewer-edit rivals retain their veto.
        val distinctEnding = raw.length >= 8 && runner >= 0 && margin >= 1.0 && best - third >= 3.2 &&
            frequency >= 4L * table.frequency(runner) &&
            table.russianLetter(winner, raw.lastIndex) != raw.last() &&
            (0 until raw.lastIndex).all { table.russianLetter(winner, it) == table.russianLetter(runner, it) }
        val anchored = raw.length >= 8 && frequency >= 100 && (margin >= 3.2 || distinctEnding)
        val common = raw.length >= 7 && frequency >= 1_500 && margin >= 2.8
        if (!(directed && frequency >= 16 && margin >= 1.6) && !anchored && !common) return null
        val word = table.word(winner)
        if (!word.all(Char::isLowerCase) || !supported(word)) return null
        val competitors = nearer()
        if (!competitors.complete) return null
        for (competitor in competitors.hits) {
            if (competitor.count <= frequency * (if (directed) 3L else 1L)) continue
            // All same-length substitutions have already competed using the actual touch distances.
            // Different lengths or swaps require another alignment, so keep the existing veto for them.
            val alternative = TypedLexicon.key(table.word(competitor.id))
            if (alternative.length != raw.length || alternative.indices.count { alternative[it] != raw[it] } > competitor.distance) return null
        }
        return word.takeUnless { expired() }
    }

    private fun neighboringEdits(raw: String, id: Int, limit: Int, missing: Int = -1): Int {
        var edits = 0
        for (i in raw.indices) {
            val actual = raw[i]
            val candidate = table.russianLetter(id, if (missing in 0..i) i + 1 else i)
            if (actual == candidate) continue
            val next = candidate - 'а'
            if (++edits > limit || next !in 0..31 || adjacentMasks[actual - 'а'] and (1 shl next) == 0) return -1
        }
        return edits
    }

    data class Alternative(val word: String, val cost: Int, val score: Double, val count: Int)

    /** An intact edge or middle fragment can survive an omission, an extra key or a transposition. */
    fun alternatives(raw: String, cost: (String) -> Int, expired: () -> Boolean): List<Alternative> {
        val n = raw.length
        if (n !in MIN..MAX || raw.any { it !in 'а'..'я' }) return emptyList()
        val masks = IntArray(32)
        for (i in raw.indices) masks[raw[i] - 'а'] = masks[raw[i] - 'а'] or (1 shl i)
        val best = ArrayList<Alternative>(4)
        val seen = HashSet<Int>()
        var visited = 0
        val fragment = if (n < 8) 2 else 3
        for (length in maxOf(MIN, n - 1)..minOf(MAX, n + 1)) for (slot in 0..2) {
            val at = position(length, slot)
            val center = if (slot == 2) n - 2 else at
            val drift = if (slot == 1) 1 else 0
            for (start in maxOf(0, center - drift)..minOf(n - 2, center + drift)) {
                val key = bucket(length, slot, raw[start] - 'а', raw[start + 1] - 'а')
                val third = if (slot == 2) -1 else 2
                for (offset in offsets[key] until offsets[key + 1]) {
                    if (visited++ and 31 == 0 && expired()) return emptyList()
                    val id = ids[offset]
                    if (fragment == 3 && table.russianLetter(id, at + third) != raw[start + third]) continue
                    if (!overlaps(id, length, masks, n) || !seen.add(id)) continue
                    val surface = table.word(id)
                    val word = TypedLexicon.key(surface)
                    val distance = cost(word)
                    if (distance > minOf(85, 8 * n) + 14) continue
                    val frequency = table.frequency(id)
                    val score = score(frequency, distance)
                    if (best.size == 3 && score <= best.last().score) continue
                    val duplicate = best.indexOfFirst { TypedLexicon.key(it.word) == word }
                    if (duplicate >= 0) {
                        if (best[duplicate].score >= score) continue
                        best.removeAt(duplicate)
                    }
                    val item = Alternative(surface, distance, score, frequency)
                    val place = best.indexOfFirst { score > it.score }
                    if (place < 0) best.add(item) else best.add(place, item)
                    if (best.size > 3) best.removeAt(3)
                }
            }
        }
        return best
    }

    private fun overlaps(id: Int, length: Int, masks: IntArray, rawLength: Int): Boolean {
        var previous = 0
        var pair = 0
        var bigrams = 0
        var trigrams = 0
        var shared = 0
        for (i in 0 until length) {
            val letter = table.russianLetter(id, i) - 'а'
            if (letter !in 0..31) return false
            val current = masks[letter]
            if (current != 0) shared++
            if ((pair shl 1) and current != 0) trigrams++
            pair = (previous shl 1) and current
            if (pair != 0) bigrams++
            previous = current
        }
        return shared >= length - 3 && bigrams >= maxOf(2, (rawLength - 1) / 2) &&
            trigrams >= maxOf(1, (rawLength - 2) / 3)
    }

    private fun position(n: Int, slot: Int) = when (slot) {
        0 -> 0
        1 -> (n - 2) / 2
        else -> n - 2
    }

    private fun bucket(n: Int, slot: Int, a: Int, b: Int) = ((n - MIN) * 3 + slot) * PAIRS + a * 32 + b

    companion object {
        const val MIN = 5
        val ALIGNED_LENGTHS = MIN..15
        const val MIN_SHIFTED = 9
        const val MAX = 20
        private const val MIN_LEAD = 18
        private const val PAIRS = 1024
    }
}
