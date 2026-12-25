// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.util.Locale

/** Compact immutable vocabulary. Prefix bounds are binary searched; ranking reads integer counts. */
internal class TypedLexicon(private val table: RupTable, private val alphabet: CharRange = 'а'..'я',
    val predictions: PredictionSpellings = PredictionSpellings()) {
    constructor(bytes: ByteArray, alphabet: CharRange = 'а'..'я', predictions: PredictionSpellings = PredictionSpellings()) :
        this(RupTable(bytes, allowHyphens = alphabet.first == 'а'), alphabet, predictions)
    val size = table.size
    private val excludedPredictions by lazy { predictions.excludedIds(table, ::lowerBound) }
    private val keyRows = if (alphabet.first == 'а') listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
        else listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val keyPositions = buildMap {
        val offsets = intArrayOf(0, 1, 3)
        keyRows.forEachIndexed { row, keys ->
            keys.forEachIndexed { column, ch -> put(ch, (4 * column + offsets[row]) to row) }
        }
    }
    private data class ShortCandidate(val word: String, val count: Int, val score: Double, val touch: Boolean)
    data class TapOption(val letter: Char, val distanceSquared: Float)
    private data class TapPath(val prefix: String, val score: Double, val first: Int, val end: Int)
    @Volatile private var commonWords: Array<ArrayList<CommonWord>>? = null
    private val spellingSearch = TypedSpellingSearch(table, ::letterBit)

    fun frequency(id: Int): Int = table.frequency(id)
    fun characterCount(id: Int): Int = table.characterCount(id)
    fun word(id: Int): String = table.word(id)

    // Require stronger evidence to offer an alternate form of a common complete word.
    fun minimumAlternativeFrequency(id: Int): Int {
        val count = frequency(id)
        return if (count < 50_000) 0 else (count / 1_000).coerceAtMost(128)
    }

    fun hasAlternativeFrequency(word: String, minimum: Int) = minimum == 0 ||
        contextId(word)?.let { frequency(it) >= minimum } == true

    fun hyphens(frequencies: Map<String, Int>, aospCompletions: List<RussianHyphens.AttestedForm>) =
        RussianHyphens(this, table.hyphenatedIds(), frequencies, aospCompletions)

    private fun lowerBound(needle: String): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (table.compareKey(mid, needle) < 0) low = mid + 1 else high = mid
        }
        return low
    }

    fun id(surface: String): Int? {
        val normalized = key(surface)
        var current = lowerBound(normalized)
        var best: Int? = null
        while (current < size && table.compareKey(current, normalized) == 0) {
            if (word(current).equals(surface, ignoreCase = true) &&
                (best == null || frequency(current) > frequency(best))) best = current
            current++
        }
        return best
    }

    /** Restore case only; never silently replace е/ё or a different spelling. */
    fun displayCase(word: String): String? = id(word)?.let(::word)?.takeIf(predictions::allows)?.let(predictions::display)

    fun standaloneCorrection(source: java.nio.ByteBuffer): CenteredRuntime? = try {
        CenteredRuntime(this, CenteredNumericModel(source, sha256()), CenteredNeighborSearch(table))
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: java.nio.BufferUnderflowException) {
        null
    }

    fun preferredCorrectionId(raw: String): Int? {
        var offset = lowerBound(raw)
        var result: Int? = null
        var lower = false
        while (offset < size && table.compareKey(offset, raw) == 0) {
            val spelling = word(offset)
            val current = result
            val isLower = spelling.all(Char::isLowerCase)
            if (current == null || isLower && !lower || isLower == lower && frequency(offset) > frequency(current)) {
                result = offset
                lower = isLower
            }
            offset++
        }
        return result
    }

    fun contextId(surface: String): Int? {
        val normalized = key(surface)
        return contextIdAt(normalized, lowerBound(normalized))
    }

    private fun contextIdAt(normalized: String, first: Int): Int? {
        var current = first
        var best: Int? = null
        while (current < size && table.compareKey(current, normalized) == 0) {
            if (best == null || frequency(current) > frequency(best)) best = current
            current++
        }
        return best
    }

    /** Repair one accidental repeat when only one exact spelling can result. */
    fun repeatedLetterCorrection(surface: String, cancelled: () -> Boolean = { false }): String? {
        if (alphabet.first != 'а' || surface.length !in 4..32) return null
        val letters = surface.lowercase(Locale.ROOT)
        var correction: String? = null
        for (index in 1 until letters.length) {
            val letter = letters[index]
            if (letter != letters[index - 1] || (index > 1 && letter == letters[index - 2])) continue
            if (cancelled()) return null
            val candidate = id(letters.removeRange(index, index + 1))?.let(::word) ?: continue
            if (correction != null) return null
            correction = candidate
        }
        return correction?.takeIf { it.all(Char::isLowerCase) && contextId(letters) == null && !cancelled() }
    }

    /** Bounded dictionary prefix search for suggestions based on tap positions. */
    fun decodeTaps(surface: String, taps: List<List<TapOption>>, contextual: Set<String>,
        cancelled: () -> Boolean): String? {
        val typed = key(surface)
        if (typed.length !in 2..24 || typed.length != taps.size || contextId(typed) != null) return null
        val literal = taps.withIndex().sumOf { (index, options) ->
            val distance = options.firstOrNull { key(it.letter.toString())[0] == typed[index] }?.distanceSquared
                ?: return null
            tapScore(distance)
        }
        // A path carries exactly the interval of dictionary keys with this prefix. A skip
        // keeps the interval and a letter narrows it. Scores and tie breaking stay unchanged.
        var beam = listOf(TapPath("", 0.0, 0, size))
        val order = compareByDescending<TapPath> { it.score }.thenBy { it.prefix }
        for (options in taps) {
            if (cancelled()) return null
            val scores = HashMap<String, TapPath>()
            fun keep(prefix: String, score: Double, first: Int, end: Int) {
                if (score > (scores[prefix]?.score ?: Double.NEGATIVE_INFINITY))
                    scores[prefix] = TapPath(prefix, score, first, end)
            }
            for ((prefix, score, first, end) in beam) {
                keep(prefix, score - 4.0, first, end)
                for ((letter, distance) in options) {
                    val ch = if (letter == 'ё') 'е' else letter
                    val at = table.letterBound(first, end, prefix.length, ch.code)
                    if (at == end || table.keyLetter(at, prefix.length) != ch.code) continue
                    val limit = table.letterBound(at + 1, end, prefix.length, ch.code + 1)
                    keep(prefix + ch, score + tapScore(distance), at, limit)
                }
            }
            beam = scores.values.sortedWith(order).take(48)
        }
        return beam.asSequence().filter { it.prefix.length >= 2 }.mapNotNull { (prefix, score, first) ->
            val id = contextIdAt(prefix, first) ?: return@mapNotNull null
            if (!predictions.allows(word(id))) return@mapNotNull null
            val rank = score + kotlin.math.ln(frequency(id).toDouble()) + if (prefix in contextual) 1.0 else 0.0
            word(id) to rank
        }.maxByOrNull { it.second }?.takeIf { it.second - literal >= 3.0 }?.first
    }

    private fun tapScore(distanceSquared: Float): Double = -distanceSquared / (2.0 * .55 * .55)

    fun sha256(): ByteArray = table.sha256()

    fun prefixSearch() = RupPrefixSearch(table)
    fun tapCandidates() = RussianTapCandidates(table, ::adjacentKeys, ::horizontalNeighbor, ::russianTapNeighbors)

    /** Prepared on the dictionary worker so a word separator can use a small in-memory shortlist. */
    @Synchronized fun prepareAutomaticCorrections(index: IntArray? = null) {
        if (commonWords != null) return
        val normalization = spellingCharacters
        val chars = CharArray(128)
        val byLength = Array(26) { ArrayList<CommonWord>() }
        for (position in 0 until (index?.size ?: size)) {
            val id = index?.get(position) ?: position
            val count = frequency(id)
            val length = table.characterCount(id)
            if (count < MIN_COMMON_TAP_COUNT || length !in 3..25 || excludedPredictions[id]) continue
            table.decodeNormalized(id, chars, normalization)
            var letters = 0L
            for (i in 0 until length) letters = letters or letterBit(chars[i])
            if (letters and 1L == 0L) {
                byLength[length].add(CommonWord(id, chars.copyOf(length), letters, kotlin.math.ln(count.toDouble())))
            }
        }
        commonWords = byLength
    }

    internal fun mixedTapOption(raw: String, cost: (String) -> Int, existing: List<String>, expired: () -> Boolean): String? {
        val words = commonWords?.getOrNull(raw.length) ?: return null
        val letters = raw.fold(0L) { mask, ch -> mask or letterBit(ch) }
        return bestMixedTap(words, raw, letters, cost, existing, expired, ::word) {
            spellingSearch.swappedWithSlips(raw, cost, excludedPredictions, expired)
        }
    }

    fun shortOmission(raw: String, taps: List<List<TapOption>>, rapid: Boolean, expired: () -> Boolean): String? =
        commonWords?.let { words -> shortOmittedKey(raw, taps, words, rapid, expired)?.let(::word)?.takeIf { it.all(Char::isLowerCase) } }

    fun dominantOmission(raw: String, expired: () -> Boolean, matches: (CharArray) -> Boolean): Int? =
        commonWords?.dominantOmission(raw, raw.fold(0L) { mask, ch -> mask or letterBit(ch) }, expired, matches)

    fun visitFrequentOmissions(raw: String, expired: () -> Boolean, minimum: Int = MIN_TWO_EDIT_COUNT,
        visit: (Int, CharArray) -> Unit) {
        val minimumScore = if (minimum == MIN_TWO_EDIT_COUNT) MIN_TWO_EDIT_SCORE else kotlin.math.ln(minimum.toDouble())
        commonWords?.getOrNull(raw.length + 1)?.forEachIndexed { i, word ->
            if ((i and 63) == 0 && expired()) return
            if (word.score >= minimumScore) visit(word.id, word.chars)
        }
    }

    fun automaticCorrection(surface: String, weighted: Boolean = true, touchNeighbors: List<Char?> = emptyList(),
        quickTranspositions: Boolean = false, expired: () -> Boolean = { false }): String? {
        val needle = key(surface)
        if (alphabet.first == 'a' && needle.length == 3) {
            val candidates = englishShortCandidates(needle, touchNeighbors, expired)
            val best = candidates.firstOrNull() ?: return null
            val margin = best.score - (candidates.getOrNull(1)?.score ?: Double.NEGATIVE_INFINITY)
            val minimumMargin = if (best.touch) 1.4 else 3.5
            return best.word.takeIf { best.count >= 50_000 && margin >= minimumMargin && !expired() }
        }
        if (needle.length !in 4..24 || needle.any { it !in alphabet } || contextId(needle) != null) return null
        if (weighted) repeatedLetterCorrection(surface, expired)?.let { return it }
        if (quickTranspositions && alphabet.first == 'a') {
            val best = adjacentTranspositions(needle, expired).singleOrNull()
            if (best != null && frequency(best) >= 50_000 && !expired()) return word(best)
        }
        val byLength = commonWords ?: return null
        val letters = needle.fold(0L) { mask, ch -> mask or letterBit(ch) }
        val rows = Array(3) { IntArray(needle.length + 1) }
        var best: CommonWord? = null
        var bestKey: String? = null
        var bestEdits = 0
        var bestScore = Double.NEGATIVE_INFINITY
        var runnerUp = Double.NEGATIVE_INFINITY
        for (length in needle.length - 1..needle.length + 1) {
            for ((index, word) in byLength[length].withIndex()) {
                if (index % 16 == 0 && expired()) return null
                val distance = if (needle.length >= 5 && word.score >= MIN_TWO_EDIT_SCORE) 2 else 1
                if (!withinLetterEdits(letters, word.letters, distance)) continue
                val edits = commonEditDistance(needle, word.chars, length, rows, distance)
                if (edits > distance) continue
                val score = word.score - 4 * edits + if (weighted && edits == 1) tapBonus(needle, word.chars, length) else 0.0
                val candidateKey = String(word.chars)
                if (candidateKey == bestKey) {
                    if (score > bestScore) { best = word; bestScore = score; bestEdits = edits }
                } else if (score > bestScore) {
                    runnerUp = bestScore; best = word; bestKey = candidateKey; bestScore = score; bestEdits = edits
                } else if (score > runnerUp) runnerUp = score
            }
        }
        if (expired()) return null
        val winner = best?.takeIf { bestScore - runnerUp >= .55 }
        if (weighted && needle.length in 6..16 && (winner == null || bestEdits > 1)) {
            uniquePhoneticName(needle, expired)?.let { return it }
        }
        if (expired()) return null
        if ((if (winner == null) weighted else bestEdits == 2) && touchNeighbors.size == needle.length) {
            val adjacent = touchNeighborWord(surface.lowercase(Locale.ROOT), touchNeighbors)
            if (adjacent != null) return adjacent
        }
        return winner?.let { word(it.id) }
    }

    fun englishShortSuggestions(surface: String, cancelled: () -> Boolean): List<String> =
        englishShortCandidates(key(surface), emptyList(), cancelled).take(3).map { it.word }

    private fun englishShortCandidates(typed: String, neighbors: List<Char?>,
        expired: () -> Boolean): List<ShortCandidate> {
        if (alphabet.first != 'a' || typed.length != 3 || typed.any { it !in alphabet } || contextId(typed) != null)
            return emptyList()
        val variant = typed.toCharArray()
        val candidates = mutableListOf<ShortCandidate>()
        fun add(id: Int, touch: Boolean) {
            val count = frequency(id)
            val score = kotlin.math.ln(count.toDouble()) + if (touch) 2.4 else 0.0
            candidates.add(ShortCandidate(word(id), count, score, touch))
        }
        for (i in typed.indices) {
            val original = typed[i]
            for (letter in alphabet) {
                if (letter == original || adjacentKeys(original, letter) != true) continue
                if (expired()) return emptyList()
                variant[i] = letter
                contextId(String(variant))?.let { add(it, neighbors.getOrNull(i)?.lowercaseChar() == letter) }
            }
            variant[i] = original
        }
        adjacentTranspositions(typed, expired).forEach { add(it, touch = false) }
        return candidates.sortedWith(compareByDescending<ShortCandidate> { it.score }.thenBy { it.word })
    }

    /** Recover a rare name with one о/а slip only when the full dictionary has no rival. */
    private fun uniquePhoneticName(needle: String, expired: () -> Boolean): String? {
        val variant = StringBuilder(needle)
        var name: Int? = null
        for ((index, letter) in needle.withIndex()) {
            val alternate = when (letter) {
                'а' -> 'о'
                'о' -> 'а'
                else -> continue
            }
            variant.setCharAt(index, alternate)
            val id = contextId(variant.toString())
            variant.setCharAt(index, letter)
            if (id == null || !word(id).first().isUpperCase()) continue
            if (name != null) return null
            name = id
        }
        val candidate = name ?: return null
        fun unambiguous(): Boolean {
            val id = contextId(variant.toString()) ?: return true
            return id == candidate
        }

        for (index in needle.indices) {
            if (expired()) return null
            val letter = needle[index]
            variant.deleteCharAt(index)
            if (!unambiguous()) return null
            variant.insert(index, letter)
            val next = needle.getOrNull(index + 1)
            if (next != null && next != letter) {
                variant.setCharAt(index, next)
                variant.setCharAt(index + 1, letter)
                if (!unambiguous()) return null
                variant.setCharAt(index + 1, next)
            }
            for (alternate in alphabet) {
                if (alternate == letter) continue
                variant.setCharAt(index, alternate)
                if (!unambiguous()) return null
            }
            variant.setCharAt(index, letter)
        }
        for (index in 0..needle.length) {
            if (expired()) return null
            variant.insert(index, alphabet.first)
            for (letter in alphabet) {
                variant.setCharAt(index, letter)
                if (!unambiguous()) return null
            }
            variant.deleteCharAt(index)
        }
        return word(candidate).takeUnless { expired() }
    }

    /** A final-key slip with exactly one adjacent spelling and a dictionary-cased target. */
    fun properNameFromAdjacentFinalKey(raw: String): String? {
        val row = keyRows.firstOrNull { raw.last() in it } ?: return null
        val column = row.indexOf(raw.last())
        val prefix = raw.dropLast(1)
        val left = row.getOrNull(column - 1)?.let { preferredCorrectionId(prefix + it) }
        val right = row.getOrNull(column + 1)?.let { preferredCorrectionId(prefix + it) }
        if (left != null && right != null) return null
        return (left ?: right)?.let(::word)?.takeIf { it.first().isUpperCase() && it.drop(1).all(Char::isLowerCase) }
    }

    fun touchNeighborWord(surface: String, touchNeighbors: List<Char?>): String? {
        val letters = surface.toCharArray()
        var match: String? = null
        for ((index, neighbor) in touchNeighbors.withIndex()) {
            if (neighbor == null) continue
            letters[index] = neighbor
            val candidate = id(String(letters))
            letters[index] = surface[index]
            if (candidate == null) continue
            if (match != null) return null
            match = word(candidate)
        }
        return match
    }

    // A single adjacent slip or reversed pair is more likely than a distant substitution.
    // Keep the same edit budget, dictionary protections and confidence margin.
    private fun tapBonus(needle: String, chars: CharArray, length: Int): Double {
        if (needle.length != length) return 0.0
        val first = needle.indices.firstOrNull { needle[it] != chars[it] } ?: return 0.0
        val second = (first + 1 until length).firstOrNull { needle[it] != chars[it] }
        if (second != null) {
            return if (second == first + 1 && needle[first] == chars[second] && needle[second] == chars[first]) 0.75 else 0.0
        }
        val adjacent = adjacentKeys(needle[first], chars[first]) ?: return 0.0
        return if (adjacent) 0.9 else -0.4
    }

    // Central columns of the lower letter row over the space key in the Russian layout.
    internal fun aboveSpace(letter: Char) = keyRows.last().indexOf(letter) in 3..6

    // Center the three visible letter rows. The legacy edit costs use a different stagger.
    internal fun russianTapNeighbors(key: Char): List<Pair<Char, Boolean>> {
        val (column, row) = keyPositions[key] ?: return emptyList()
        fun centered(row: Int, index: Int) = index + (keyRows.first().length - keyRows[row].length) / 2
        val x = centered(row, column / 4)
        return buildList {
            for (r in maxOf(0, row - 1)..minOf(keyRows.lastIndex, row + 1)) {
                keyRows[r].forEachIndexed { index, c ->
                    val dx = kotlin.math.abs(centered(r, index) - x)
                    if (c != key && dx <= 1) add(c to (r != row && dx == 1))
                }
            }
        }
    }

    fun adjacentKeys(fromLetter: Char, toLetter: Char): Boolean? {
        val from = keyPositions[fromLetter] ?: return null
        val to = keyPositions[toLetter] ?: return null
        return kotlin.math.abs(from.first - to.first) <= 4 && kotlin.math.abs(from.second - to.second) <= 1
    }

    fun horizontalNeighbor(letter: Char, direction: Int): Char? {
        val position = keyPositions[letter] ?: return null
        // Positions use quarter-key units, with the stagger of each row below one key.
        return keyRows[position.second].getOrNull(position.first / 4 + direction)
    }

    fun squaredKeyDistance(fromLetter: Char, toLetter: Char): Double? {
        val from = keyPositions[fromLetter] ?: return null
        val to = keyPositions[toLetter] ?: return null
        val dx = (from.first - to.first) * .25
        val dy = from.second - to.second
        return dx * dx + dy * dy
    }

    fun horizontalNeighborDirection(fromLetter: Char, toLetter: Char): Int? {
        val from = keyPositions[fromLetter] ?: return null
        val to = keyPositions[toLetter] ?: return null
        val step = to.first - from.first
        return (step / 4).takeIf { from.second == to.second && kotlin.math.abs(step) == 4 }
    }

    private fun letterBit(char: Char) = if (char in alphabet) 2L shl (char - alphabet.first) else 1L

    fun prefixIds(prefix: String): IntRange {
        val key = key(prefix)
        return lowerBound(key) until lowerBound(key + '\uffff')
    }

    fun complete(prefix: String, limit: Int = 3, allowed: ((String) -> Boolean)? = null): List<String> =
        complete(prefix, limit, allowed, null)

    fun complete(prefix: String, limit: Int, allowed: ((String) -> Boolean)?,
        defer: ((String, Int) -> Boolean)?): List<String> {
        if (prefix.isEmpty() || limit < 1 || size == 0) return emptyList()
        val best = IntArray(limit) { -1 }
        val scores = LongArray(limit) { -1 }
        val ordinaryPriority = if (defer == null) 0L else 1L shl 32
        for (id in prefixIds(prefix)) {
            if (excludedPredictions[id]) continue
            val count = frequency(id)
            if (ordinaryPriority + count <= scores.last()) continue
            val candidate = if (allowed == null && defer == null) "" else word(id)
            if (allowed?.invoke(candidate) == false) continue
            val score = count + if (defer?.invoke(candidate, id) == true) 0L else ordinaryPriority
            if (score <= scores.last()) continue
            val rank = scores.indexOfFirst { score > it }
            best.copyInto(best, rank + 1, rank, best.lastIndex)
            scores.copyInto(scores, rank + 1, rank, scores.lastIndex)
            best[rank] = id
            scores[rank] = score
        }
        val exact = displayCase(prefix)?.takeIf { allowed == null || allowed(it) }
        return buildList {
            if (exact != null) add(exact)
            best.filter { it >= 0 }.forEach { add(word(it)) }
        }.distinctBy { it.lowercase(Locale.ROOT) }.take(limit)
    }
    fun prepareSpellingPrefilter() = spellingSearch.prepare()

    /** Bounded local spelling search: reusable rows, no per-entry strings or model allocation. */
    fun correct(surface: String, limit: Int = 3, cancelled: () -> Boolean = { false }): List<String> {
        val needle = key(surface)
        if (needle.length !in 3..32 || limit < 1) return emptyList()
        if (cancelled()) return emptyList()
        val best = spellingSearch.find(needle, limit, excludedPredictions, cancelled) ?: return emptyList()
        return (listOfNotNull(repeatedLetterCorrection(surface, cancelled)?.takeIf(predictions::allows)) + best)
            .distinctBy(::key).take(limit)
    }

    companion object {
        const val MIN_TWO_EDIT_COUNT = 20_000
        private val MIN_TWO_EDIT_SCORE = kotlin.math.ln(MIN_TWO_EDIT_COUNT.toDouble())
        fun key(word: String) = word.lowercase(Locale.ROOT).replace('ё', 'е')
    }
}
