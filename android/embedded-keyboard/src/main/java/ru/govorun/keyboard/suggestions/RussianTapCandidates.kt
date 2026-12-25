// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p

internal const val MIN_NEIGHBOR_FREQUENCY = 150

/** Positional postings contain only ids from the shared RUP. Built on the dictionary worker. */
internal class RussianTapCandidates(
    internal val table: RupTable,
    adjacent: (Char, Char) -> Boolean?,
    horizontalNeighbor: (Char, Int) -> Char?,
    tapNeighbors: (Char) -> List<Pair<Char, Boolean>>,
) {
    private val letters = Array(32) { first ->
        (0 until 32).filter { first == it || adjacent('а' + first, 'а' + it) == true }.toIntArray()
    }
    private val adjacentMasks = IntArray(32) { first -> letters[first].fold(0) { bits, i -> bits or (1 shl i) } }
    // Check ambiguity across both physical offsets and centered row layouts.
    private val ambiguityLetters = Array(32) { i ->
        (letters[i].toList() + tapNeighbors('а' + i).map { it.first - 'а' }).distinct().toIntArray()
    }
    private val alternateMasks = IntArray(32) { first -> ambiguityLetters[first].fold(0) { bits, i -> bits or (1 shl i) } }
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

    /** Include the literal fragment so a simpler split can veto a two-slip suggestion. */
    fun neighboringWords(raw: String, dictionary: TypedLexicon, expired: () -> Boolean): List<Int> {
        val ids = mutableListOf<Int>()
        dictionary.contextId(raw)?.let(ids::add)
        val variant = raw.toCharArray()
        for (i in raw.indices) {
            if (expired()) return emptyList()
            for (letter in letters[raw[i] - 'а']) {
                val c = 'а' + letter
                if (c == raw[i]) continue
                variant[i] = c
                dictionary.contextId(String(variant))?.let(ids::add)
            }
            variant[i] = raw[i]
        }
        return ids
    }

    internal fun uniquePair(raw: String, winner: Int, expired: () -> Boolean): Boolean {
        if (raw.length !in MIN..MAX) return false
        val complete = visitAnchor(raw, ambiguityLetters, expired) { id ->
            if (id != winner && neighboringEdits(raw, id, 2, masks = alternateMasks) >= 0) return false
        }
        if (!complete) return false
        // At most two edits cannot break all three disjoint pairs in a longer
        // spelling. Its surviving pair shifts left by the preceding omissions.
        for (missing in 1..2) {
            val n = raw.length + missing
            if (n > MAX) return false
            for (slot in 0..2) {
                val at = position(n, slot)
                for (i in maxOf(0, at - missing)..minOf(at, raw.length - 2)) {
                    val key = bucket(n, slot, raw[i] - 'а', raw[i + 1] - 'а')
                    for (p in offsets[key] until offsets[key + 1]) {
                        if (p and 63 == 0 && expired()) return false
                        val id = ids[p]
                        if (missing == 2) {
                            if (table.matchesTwoOmissions(id, raw)) return false
                        } else if (internalGapEdits(raw, id, 1, alternateMasks) in 0..1 ||
                            neighboringEdits(raw, id, 1, 0, alternateMasks) in 0..1 ||
                            neighboringEdits(raw, id, 1, raw.length, alternateMasks) in 0..1) return false
                    }
                }
            }
        }
        return !expired()
    }

    /** Rank one and two neighboring substitutions using the same index as ordinary tap suggestions. */
    fun adjacentPair(raw: String, expired: () -> Boolean,
        score: (Int, String) -> Double): String? {
        var winner: String? = null
        var winnerEdits = 0
        var best = Double.NEGATIVE_INFINITY
        var second = Double.NEGATIVE_INFINITY
        val complete = visitAnchor(raw, letters, expired) { id ->
            val edits = neighboringEdits(raw, id, 2)
            if (edits !in 1..2 || table.frequency(id) < MIN_NEIGHBOR_FREQUENCY) return@visitAnchor
            val spelling = table.word(id)
            if (!spelling.all(Char::isLowerCase)) return@visitAnchor
            val value = score(id, spelling)
            if (spelling == winner) {
                best = maxOf(best, value)
            } else if (value > best) {
                second = best
                best = value
                winner = spelling
                winnerEdits = edits
            } else {
                second = maxOf(second, value)
            }
        }
        return winner.takeIf { complete && winnerEdits == 2 && best - second >= .85 }
    }

    internal fun score(frequency: Int, distance: Int) = 2.4 * ln1p(frequency.toDouble()) - distance

    /** Several independent taps on the same side of their keys can destroy every exact anchor. */
    fun shifted(raw: String, expired: () -> Boolean): String? {
        if (raw.length !in MIN_SHIFTED..MAX) return null
        return shiftedMatch(raw, minOf(6, raw.length / 2), expired)?.word
    }

    private fun shiftedMatch(raw: String, budget: Int, expired: () -> Boolean): Match? {
        if (expired() || raw.any { it !in 'а'..'я' }) return null
        var match: Match? = null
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
                val prior = match
                if (prior != null && TypedLexicon.key(prior.word) != TypedLexicon.key(word)) return null
                if (prior == null || count > prior.count) match = Match(word, edits, count)
            }) return null
        }
        return match
    }

    private inline fun visitAnchor(raw: String, choices: Array<IntArray>, expired: () -> Boolean,
        missing: Int = -1, tail: Int = 0, firstSlot: Int = 0, visit: (Int) -> Unit): Boolean {
        val n = raw.length + if (missing < 0) tail else 1
        var narrowest = -1
        var start = 0
        var smallest = Int.MAX_VALUE
        for (slot in firstSlot..2) {
            val anchor = position(n, slot)
            if (missing == anchor || missing == anchor + 1) continue
            val pos = if (missing in 0 until anchor) anchor - 1 else anchor
            if (pos >= raw.lastIndex) continue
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

    internal fun adjacentLetter(raw: Char, index: Int) = adjacentMasks[raw - 'а'] and (1 shl index) != 0

    internal fun horizontalLetter(from: Int, to: Int) = horizontal.any { it[from].last() == to }

    internal inline fun visitNeighbors(raw: String, expired: () -> Boolean, missing: Int = -1, visit: (Int) -> Unit) =
        visitAnchor(raw, letters, expired, missing, visit = visit)

    internal fun neighboringEdits(raw: String, id: Int, limit: Int, missing: Int = -1,
        masks: IntArray = adjacentMasks): Int {
        var edits = 0
        for (i in raw.indices) {
            val actual = raw[i]
            val candidate = table.russianLetter(id, if (missing in 0..i) i + 1 else i)
            if (actual == candidate) continue
            val next = candidate - 'а'
            if (++edits > limit || next !in 0..31 || masks[actual - 'а'] and (1 shl next) == 0) return -1
        }
        return edits
    }

    data class Alternative(val word: String, val cost: Int, val score: Double, val count: Int)

    // Keep the best alignment before and after a single skipped dictionary letter.
    // This visits each spelling once per anchor rather than once per possible gap.
    private fun internalGapEdits(raw: String, id: Int, limit: Int, masks: IntArray = adjacentMasks): Int {
        val over = limit + 1
        val first = table.russianLetter(id, 0)
        if (first !in 'а'..'я' || masks[raw[0] - 'а'] and (1 shl (first - 'а')) == 0) return -1
        var straight = if (first == raw[0]) 0 else 1
        var skipped = over
        var current = table.russianLetter(id, 1)
        for (i in 1 until raw.length) {
            val actual = raw[i]
            val mask = masks[actual - 'а']
            val next = table.russianLetter(id, i + 1)
            skipped = when {
                next == actual -> minOf(straight, skipped)
                next in 'а'..'я' && mask and (1 shl (next - 'а')) != 0 -> minOf(straight, skipped) + 1
                else -> over
            }
            if (current != actual) {
                if (current !in 'а'..'я' || mask and (1 shl (current - 'а')) == 0) straight = over
                else straight++
            }
            if (straight > limit && skipped > limit) return -1
            current = next
        }
        return skipped
    }

    fun extraManualReadings(raw: String, cost: (String) -> Int, expired: () -> Boolean): List<Alternative> {
        // At least three unchanged keys and a consistent direction. The automatic path
        // still needs nine letters and keeps its more restrictive edit budget.
        if (raw.length in 7 until MIN_SHIFTED) {
            val shifted = shiftedMatch(raw, 4, expired) ?: return emptyList()
            val distance = cost(TypedLexicon.key(shifted.word))
            return listOf(Alternative(shifted.word, distance, score(shifted.count, distance), shifted.count))
        }
        return twoExtraTaps(raw, cost, expired).filter { it.word.all(Char::isLowerCase) }
    }

    /**
     * Two surplus touches, with at most one neighboring substitution. At least one of
     * the first and last pairs must be intact, though the two letters can be separated
     * by surplus touches. Probe those postings without widening the normal edit search.
     */
    fun twoExtraTaps(raw: String, cost: (String) -> Int, expired: () -> Boolean): List<Alternative> {
        if (raw.length !in EXTRA_LENGTHS || expired() || raw.any { it !in 'а'..'я' }) return emptyList()
        val length = raw.length - 2
        val exact = IntArray(32)
        val nearby = IntArray(32) // Includes the pressed key.
        for (i in raw.indices) {
            val c = raw[i] - 'а'
            exact[c] = exact[c] or (1 shl i)
            for (other in letters[c]) nearby[other] = nearby[other] or (1 shl i)
        }
        val matches = mutableMapOf<String, Alternative>()
        var visited = 0
        for (slot in 0..2 step 2) {
            val start = position(length, slot)
            for (i in start..start + 2) for (j in i + 1..start + 3) {
                val key = bucket(length, slot, raw[i] - 'а', raw[j] - 'а')
                for (offset in offsets[key] until offsets[key + 1]) {
                    if (visited++ and 31 == 0 && expired()) return emptyList()
                    val id = ids[offset]
                    val count = table.frequency(id)
                    if (count < 15 || !matchesExtraTaps(id, length, exact, nearby)) continue
                    val word = table.word(id)
                    val normalized = TypedLexicon.key(word)
                    val previous = matches[normalized]
                    if (previous != null && previous.count >= count) continue
                    val distance = cost(normalized)
                    matches[normalized] = Alternative(word, distance, score(count, distance), count)
                }
            }
        }
        return if (expired()) emptyList() else matches.values.sortedByDescending { it.score }
    }

    private fun matchesExtraTaps(id: Int, length: Int, exact: IntArray, nearby: IntArray): Boolean {
        // Bit d means d surplus touches have been skipped so far. Before consuming
        // the next letter, each path can skip any of the remaining two touches.
        fun skip(bits: Int) = (bits or (bits shl 1) or (bits shl 2)) and 7
        var straight = 1
        var withSlip = 1
        for (i in 0 until length) {
            val c = table.russianLetter(id, i) - 'а'
            if (c !in 0..31) return false
            val match = exact[c] ushr i
            withSlip = (skip(withSlip) and match) or (skip(straight) and (nearby[c] ushr i))
            if (withSlip == 0) return false
            straight = skip(straight) and match
        }
        // Remaining surplus touches may follow the final dictionary letter.
        return true
    }

    // Manual choices only. Retain the established ordering for short completions
    // before filling any remaining places with more heavily damaged spellings.
    fun unfinished(raw: String, cost: (String) -> Int, expired: () -> Boolean): List<Alternative> {
        if (raw.length !in 6 until MAX || raw.any { it !in 'а'..'я' }) return emptyList()
        val result = mutableListOf<Alternative>()
        val extra = mutableListOf<Alternative>()
        // Keep four literal letters even when every other tap hit an adjacent key.
        val budget = minOf(6, raw.length - 4)
        fun collect(id: Int, tail: Int, edits: Int) {
            if (edits !in 0..budget) return
            // A slip beside a missing letter can also align as a single omission.
            // Only a genuine interior gap can have zero remaining substitutions.
            if (edits == 0 && (tail != 0 || table.russianLength(id) == raw.length)) return
            val count = table.frequency(id)
            val established = tail > 0 && edits <= 2 && count >= 15
            // A gap can slide between letters, so require one more literal match.
            // Low-frequency words need a long prefix with stronger evidence.
            val exact = raw.length - edits
            if (count < 15 && (raw.length < 10 || exact < 6)) return
            if (tail == 0 && exact < 5 && table.russianLength(id) > raw.length) return
            val word = table.word(id)
            if (!word.all(Char::isLowerCase)) return
            val distance = cost(TypedLexicon.key(word).dropLast(tail))
            val target = if (established) result else extra
            target.add(Alternative(word, distance, score(count, distance), count))
        }
        for (tail in 1..minOf(2, MAX - raw.length)) {
            val complete = visitAnchor(raw, letters, expired, tail = tail) { id ->
                val edits = neighboringEdits(raw, id, if (tail == 1) budget else 2)
                collect(id, tail, edits)
                // The first or middle pair also covers a missing penultimate letter.
                if (tail == 1 && edits < 0 && raw.length >= 8) {
                    val last = table.russianLetter(id, raw.length)
                    if (last in 'а'..'я' && adjacentMasks[raw.last() - 'а'] and (1 shl (last - 'а')) != 0)
                        collect(id, 0, neighboringEdits(raw, id, budget, raw.lastIndex))
                }
            }
            if (!complete) return emptyList()
        }
        if (raw.length >= 8 && result.size < 2) {
            val full = visitAnchor(raw, letters, expired) { id ->
                collect(id, 0, neighboringEdits(raw, id, budget))
            }
            if (!full) return emptyList()
            // Every earlier internal omission leaves the final pair aligned.
            val gaps = visitAnchor(raw, letters, expired, missing = 1, firstSlot = 2) { id ->
                collect(id, 0, internalGapEdits(raw, id, budget))
            }
            if (!gaps) return emptyList()
        }
        if (result.isEmpty() && extra.isEmpty()) return emptyList()
        // A more distant ending must not push an existing one-letter completion out of view.
        result.sortWith(compareBy<Alternative> { it.word.length }.thenByDescending { it.score })
        extra.sortByDescending { it.score }
        result.addAll(extra)
        return result.distinctBy { TypedLexicon.key(it.word) }.take(3)
    }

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
        // Require seven intended letters, at least six of them intact.
        val EXTRA_LENGTHS = 9..14
        val ALIGNED_LENGTHS = MIN..15
        const val MIN_SHIFTED = 9
        const val MAX = 20
        private const val PAIRS = 1024
    }
}

/** Fill spare places only. Rare completions must never trigger a replacement or displace a common one. */
internal fun List<RussianTapCandidates.Alternative>.forManualSelection(prefix: String): List<RussianTapCandidates.Alternative> {
    val limit = minOf(95, prefix.length * 7)
    val common = filter { it.count >= 15 && it.cost <= limit }
    if (prefix.length < 10 || common.size >= 2 || common.size == size) return common
    val typed = TypedLexicon.key(prefix)
    val closest = minOf { it.cost }
    val rare = filter { option ->
        option.count in 1..14 && option.cost == closest && option.cost <= limit &&
            option.word.length == prefix.length && option.word.all(Char::isLowerCase) && run {
                val word = TypedLexicon.key(option.word)
                typed.indices.count { typed[it] != word[it] } in 1..minOf(3, typed.length / 4)
            }
    }
    return common + rare
}
