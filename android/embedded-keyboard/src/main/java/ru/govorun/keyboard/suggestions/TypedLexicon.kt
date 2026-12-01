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
    private data class TapPath(val prefix: String, val score: Double)
    @Volatile private var commonWords: Array<ArrayList<CommonWord>>? = null

    fun frequency(id: Int): Int = table.frequency(id)
    fun characterCount(id: Int): Int = table.characterCount(id)
    fun word(id: Int): String = table.word(id)
    fun hyphens(frequencies: Map<String, Int>) = RussianHyphens(this, table.hyphenatedIds(), frequencies)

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

    fun standaloneCorrection(bytes: ByteArray): CenteredRuntime? = try {
        CenteredRuntime(this, CenteredNumericModel(bytes, sha256()), CenteredNeighborSearch(table))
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
        var current = lowerBound(normalized)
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
        var beam = listOf(TapPath("", 0.0))
        for (options in taps) {
            if (cancelled()) return null
            val scores = HashMap<String, Double>()
            fun keep(prefix: String, score: Double) {
                if (score > scores.getOrDefault(prefix, Double.NEGATIVE_INFINITY)) scores[prefix] = score
            }
            for ((prefix, score) in beam) {
                keep(prefix, score - 4.0)
                for ((letter, distance) in options) {
                    val next = prefix + if (letter == 'ё') 'е' else letter
                    val id = lowerBound(next)
                    if (id < size && key(word(id)).startsWith(next)) keep(next, score + tapScore(distance))
                }
            }
            beam = scores.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }
                .thenBy { it.key }).take(48).map { TapPath(it.key, it.value) }
        }
        return beam.asSequence().filter { it.prefix.length >= 2 }.mapNotNull { (prefix, score) ->
            val id = contextId(prefix) ?: return@mapNotNull null
            if (!predictions.allows(word(id))) return@mapNotNull null
            val rank = score + kotlin.math.ln(frequency(id).toDouble()) + if (prefix in contextual) 1.0 else 0.0
            word(id) to rank
        }.maxByOrNull { it.second }?.takeIf { it.second - literal >= 3.0 }?.first
    }

    private fun tapScore(distanceSquared: Float): Double = -distanceSquared / (2.0 * .55 * .55)

    fun sha256(): ByteArray = table.sha256()

    fun prefixSearch() = RupPrefixSearch(table)
    fun tapCandidates() = RussianTapCandidates(table, ::adjacentKeys, ::horizontalNeighbor)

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
                if ((letters and word.letters.inv()).countOneBits() > distance ||
                    (word.letters and letters.inv()).countOneBits() > distance) continue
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

    private fun adjacentTranspositions(typed: String, expired: () -> Boolean): List<Int> {
        val variant = typed.toCharArray()
        val ids = mutableListOf<Int>()
        for (i in 0 until typed.lastIndex) {
            if (expired()) return emptyList()
            if (typed[i] == typed[i + 1]) continue
            variant[i] = typed[i + 1]
            variant[i + 1] = typed[i]
            contextId(String(variant))?.let(ids::add)
            variant[i] = typed[i]
            variant[i + 1] = typed[i + 1]
        }
        return ids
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

    fun adjacentKeys(fromLetter: Char, toLetter: Char): Boolean? {
        val from = keyPositions[fromLetter] ?: return null
        val to = keyPositions[toLetter] ?: return null
        return kotlin.math.abs(from.first - to.first) <= 4 && kotlin.math.abs(from.second - to.second) <= 1
    }

    fun missingAdjacentLetter(raw: String, word: String): Boolean {
        if (word.length != raw.length + 1) return false
        val index = raw.indices.firstOrNull { raw[it] != word[it] } ?: return false
        return index > 0 && raw.regionMatches(index, word, index + 1, raw.length - index) &&
            (adjacentKeys(raw[index - 1], word[index]) == true ||
                adjacentKeys(raw[index], word[index]) == true)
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

    fun twoTapsShiftedTogether(raw: String, word: String): Boolean {
        if (raw.length != word.length) return false
        val changed = raw.indices.filter { raw[it] != word[it] }
        if (changed.size != 2 || changed[1] != changed[0] + 1) return false
        val (first, second) = changed
        val direction = horizontalNeighborDirection(raw[first], word[first]) ?: return false
        return horizontalNeighborDirection(raw[second], word[second]) == direction
    }

    private fun letterBit(char: Char) = if (char in alphabet) 2L shl (char - alphabet.first) else 1L

    fun prefixIds(prefix: String): IntRange {
        val key = key(prefix)
        return lowerBound(key) until lowerBound(key + '\uffff')
    }

    fun complete(prefix: String, limit: Int = 3, allowed: ((String) -> Boolean)? = null): List<String> {
        if (prefix.isEmpty() || limit < 1 || size == 0) return emptyList()
        val best = IntArray(limit) { -1 }
        for (id in prefixIds(prefix)) {
            if (excludedPredictions[id]) continue
            for (rank in best.indices) {
                if (best[rank] >= 0 && frequency(id) <= frequency(best[rank])) continue
                if (allowed != null && !allowed(word(id))) break
                for (move in best.lastIndex downTo rank + 1) best[move] = best[move - 1]
                best[rank] = id
                break
            }
        }
        val exact = displayCase(prefix)?.takeIf { allowed == null || allowed(it) }
        return buildList {
            if (exact != null) add(exact)
            best.filter { it >= 0 }.forEach { add(word(it)) }
        }.distinctBy { it.lowercase(Locale.ROOT) }.take(limit)
    }

    /** Bounded local spelling search: reusable rows, no per-entry strings or model allocation. */
    fun correct(surface: String, limit: Int = 3, cancelled: () -> Boolean = { false }): List<String> {
        val needle = key(surface)
        if (needle.length !in 3..32 || limit < 1) return emptyList()
        val distance = if (needle.length >= 5) 2 else 1
        if (cancelled()) return emptyList()
        val chars = CharArray(128)
        val normalization = spellingCharacters
        val rows = Array(3) { IntArray(needle.length + 1) }
        val best = IntArray(limit) { -1 }
        val scores = DoubleArray(limit) { Double.NEGATIVE_INFINITY }
        for (id in 0 until size) {
            if (id % 256 == 0 && cancelled()) return emptyList()
            if (excludedPredictions[id]) continue
            val length = table.characterCount(id)
            if (kotlin.math.abs(length - needle.length) > distance) continue
            table.decodeNormalized(id, chars, normalization)
            val edits = commonEditDistance(needle, chars, length, rows, distance)
            if (edits > distance) continue
            val score = kotlin.math.ln(frequency(id).toDouble() + 1) - 4 * edits
            for (rank in best.indices) {
                if (score <= scores[rank]) continue
                for (move in best.lastIndex downTo rank + 1) {
                    best[move] = best[move - 1]; scores[move] = scores[move - 1]
                }
                best[rank] = id; scores[rank] = score
                break
            }
        }
        return (listOfNotNull(repeatedLetterCorrection(surface, cancelled)?.takeIf(predictions::allows)) + best.filter { it >= 0 }.map(::word))
            .distinctBy(::key).take(limit)
    }

    companion object {
        const val MIN_TWO_EDIT_COUNT = 20_000
        private val MIN_TWO_EDIT_SCORE = kotlin.math.ln(MIN_TWO_EDIT_COUNT.toDouble())
        // Exact Character lowercase mapping, not a language-specific shortcut. 128 KiB shared
        // across lexicons; lazy so prefix-only lookups do not pay spelling initialization.
        private val spellingCharacters by lazy {
            CharArray(65_536) { code -> code.toChar().lowercaseChar().let { if (it == 'ё') 'е' else it } }
        }
        fun key(word: String) = word.lowercase(Locale.ROOT).replace('ё', 'е')
    }
}
