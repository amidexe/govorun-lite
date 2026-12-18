// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.abs
import kotlin.math.ln1p
import kotlin.math.roundToInt

/** Rank nearby dictionary spellings and observed continuations of the preceding text on the same tap geometry. */
internal class RussianUnknownWordCorrection(
    internal val dictionary: TypedLexicon,
    internal val context: RussianWordContext,
    internal val conversation: RussianWordContext?,
    private val standalone: CenteredRuntime?,
    private val placeSpellings: RussianPlaceSpellings?,
) {
    private val substitution = IntArray(32 * 32) { code ->
        val distance = dictionary.squaredKeyDistance('а' + code / 32, 'а' + code % 32)
        when {
            code / 32 == code % 32 -> 0
            distance == null -> 34
            else -> (3 + 8 * distance).roundToInt().coerceAtMost(34)
        }
    }

    /** Compare a literal unknown spelling with competing alignments of the whole observed word. */
    fun decodeUnknown(raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
        nearby: RupPrefixSearch.Result, candidates: RussianTapCandidates,
        supported: (String) -> Boolean, rapidRun: Boolean, expired: () -> Boolean): String? {
        if (!nearby.complete || expired()) return null
        // A missed space between two known words can explain every tap at its actual position.
        // Let boundary recovery decide whether there is enough evidence to insert that space.
        for (cut in 2..raw.length - 2) {
            val left = dictionary.preferredCorrectionId(raw.substring(0, cut)) ?: continue
            val right = dictionary.preferredCorrectionId(raw.substring(cut)) ?: continue
            if (minOf(dictionary.frequency(left), dictionary.frequency(right)) >= 100) return null
        }
        val alignment = alignmentCost(raw, taps)
        val last = history.lastOrNull()?.let(dictionary::contextId)
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        var winner: String? = null
        var best = Double.NEGATIVE_INFINITY
        var second = Double.NEGATIVE_INFINITY
        val scored = HashSet<Int>()
        fun consider(id: Int) {
            if (!scored.add(id)) return
            val surface = dictionary.word(id)
            val key = TypedLexicon.key(surface)
            if (key.any { it !in 'а'..'я' } || abs(key.length - raw.length) > 2) return
            val support = if (last == null) 0L else maxOf(context.correctionSupport(first, last, id),
                conversation?.correctionSupport(first, last, id) ?: 0L)
            // A missing dictionary letter and an actual recorded touch have different evidential weight.
            // Dropping an observed touch must beat explanations which account for it.
            val discarded = (raw.length - key.length).coerceAtLeast(0)
            val score = languageScore(dictionary.frequency(id), support) - .09 * alignment(key) - 2.0 * discarded
            if (score > best) {
                second = best
                best = score
                winner = surface
            } else if (score > second) second = score
        }
        for (hit in nearby.hits) {
            if (expired()) return null
            consider(hit.id)
        }
        val alternatives = candidates.alternatives(raw, alignment, expired)
        for (option in alternatives) dictionary.contextId(option.word)?.let(::consider)
        // Longer strings carry more evidence that the literal is accidental. Keep it when either
        // it or another dictionary spelling is competitive with the proposed replacement.
        val literalScore = (1.5 - 1.75 * (raw.length - 5)).coerceAtLeast(-4.0)
        val word = winner
        // Speed alone cannot choose between competing spellings. Only reconsider keeping
        // the literal when the winning alignment also explains two measured edge taps.
        val margin = 1.05
        if (expired() || word != null && best - second < margin) return null
        if (word == null || best - literalScore < margin && (!rapidRun || best - (literalScore - .60) < margin ||
                !alignment.supportsOmissionWithSlips(TypedLexicon.key(word)))) {
            if (nearby.hits.isNotEmpty()) return null
            return recoverExtraTaps(raw, taps, alignment, candidates, alternatives, supported, expired)
        }
        return word.takeIf { it.all(Char::isLowerCase) && supported(it) }
    }

    /** Only the last resort for an unlisted word with no dictionary reading within two edits. */
    private fun recoverExtraTaps(raw: String, taps: List<List<TypedLexicon.TapOption>>, alignment: RussianTapAlignment,
        candidates: RussianTapCandidates, alternatives: List<RussianTapCandidates.Alternative>,
        supported: (String) -> Boolean, expired: () -> Boolean): String? {
        if (raw.length !in RussianTapCandidates.EXTRA_LENGTHS || taps.size != raw.length || expired() ||
            standalone?.unlikelySpelling(raw) != true ||
            taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == raw[i] } }) return null
        val choice = candidates.twoExtraTaps(raw, alignment, expired).singleOrNull() ?: return null
        val key = TypedLexicon.key(choice.word)
        if (!alignment.supportsExtraTaps(key)) return null
        return choice.word.takeIf { choice.count >= MIN_COMMON_TAP_COUNT &&
            choice.cost <= RussianTapAlignment.TWO_EXTRA_AND_SLIP &&
            alternatives.none { other -> other.score >= choice.score - RussianTapAlignment.REPEAT } &&
            it.all(Char::isLowerCase) && supported(it) && !expired() }
    }

    /** One measured neighboring key, optionally accompanied by one missing key anywhere in the word. */
    private fun measuredNeighbor(raw: String, word: CharArray, taps: List<List<TypedLexicon.TapOption>>?): Boolean {
        val missing = when (word.size - raw.length) {
            0 -> -1..-1
            1 -> word.indices
            else -> return false
        }
        for (skip in missing) {
            var changed = -1
            for (i in raw.indices) {
                val letter = word[if (skip >= 0 && i >= skip) i + 1 else i]
                if (letter == raw[i]) continue
                if (changed >= 0 || dictionary.adjacentKeys(raw[i], letter) != true ||
                    taps?.get(i)?.none { it.letter.lowercaseChar() == letter } == true) {
                    changed = -1
                    break
                }
                changed = i
            }
            if (changed >= 0) return true
        }
        return false
    }

    /** In four taps the same key was struck three times, interrupted by one other letter. */
    fun repeatedKeyBurst(raw: String, nearest: () -> RupPrefixSearch.Result): String? {
        for (i in 0..raw.length - 4) {
            val first = raw[i]
            val second = raw[i + 1]
            val third = raw[i + 2]
            if (raw[i + 3] != first || (second == first) == (third == first)) continue
            val other = if (second == first) third else second
            val compact = raw.replaceRange(i, i + 4, "$first$other")
            val id = dictionary.preferredCorrectionId(compact) ?: continue
            if (dictionary.frequency(id) < MIN_COMMON_TAP_COUNT) continue
            val near = nearest()
            if (!near.complete || near.hits.any { it.distance < 2 }) return null
            val winner = near.hits.singleOrNull { it.count >= MIN_COMMON_TAP_COUNT } ?: return null
            return dictionary.word(id).takeIf { winner.id == id && it.all(Char::isLowerCase) }
        }
        return null
    }

    /** A long word with a missed key and an adjacent-key slip can have just one dictionary reading. */
    fun uniqueOmissionWithNeighbor(raw: String, nearest: RupPrefixSearch.Result): String? {
        if (!nearest.complete) return null
        val hit = nearest.hits.singleOrNull() ?: return null
        if (hit.distance != 2 || hit.count < 5 || dictionary.characterCount(hit.id) != raw.length + 1) return null
        val word = dictionary.word(hit.id)
        val key = TypedLexicon.key(word)
        if (raw.first() != key.first() || raw.last() != key.last() ||
            maxOf(raw.commonPrefixWith(key).length, raw.commonSuffixWith(key).length) * 2 < raw.length) return null
        return word.takeIf { it.all(Char::isLowerCase) && measuredNeighbor(raw, key.toCharArray(), null) }
    }

    fun hasMeasuredOmission(raw: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean): Boolean {
        var found = false
        dictionary.visitFrequentOmissions(raw, expired, minimum = 1_500) { _, word ->
            if (raw.length >= 6 && raw[0] != word[0] && raw[1] != word[1] &&
                raw.last() != word.last() && raw[raw.lastIndex - 1] != word[word.lastIndex - 1]) return@visitFrequentOmissions
            if (!found && measuredNeighbor(raw, word, taps)) found = true
        }
        return found && !expired()
    }

    fun dominantOmission(raw: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean): String? {
        val id = dictionary.dominantOmission(raw, expired) { word -> measuredNeighbor(raw, word, taps) } ?: return null
        return dictionary.word(id).takeIf { it.all(Char::isLowerCase) && !expired() }
    }

    fun decisiveMeasuredEdit(raw: String, taps: List<List<TypedLexicon.TapOption>>, nearest: RupPrefixSearch.Result,
        agreesInIsolation: (String) -> Boolean = { false }): String? {
        if (!nearest.complete) return null
        val first = nearest.hits.firstOrNull() ?: return null
        val rival = nearest.hits.getOrNull(1)
        when (first.distance) {
            1 -> if (dictionary.characterCount(first.id) != raw.length || rival?.distance == 1) return null
            2 -> if (dictionary.characterCount(first.id) != raw.length + 1 || first.count < 1_500 ||
                first.count < 16L * (rival?.count ?: 0)) return null
            else -> return null
        }
        val word = dictionary.word(first.id)
        if (!word.all(Char::isLowerCase) || !measuredNeighbor(raw, TypedLexicon.key(word).toCharArray(), taps)) return null
        if (first.distance == 1) {
            val needsConfirmation = first.count < 750 || dictionary.prefixIds(word).any {
                dictionary.characterCount(it) == word.length + 1 && 2L * dictionary.frequency(it) >= first.count
            }
            if (needsConfirmation && !agreesInIsolation(word)) return null
        }
        return word
    }

    /** Compare spellings supported by every displaced touch. A frequency lead alone cannot validate a distant key. */
    fun adjacentSpelling(raw: String, taps: List<List<TypedLexicon.TapOption>>, nearest: RupPrefixSearch.Result): String? {
        if (!nearest.complete || nearest.hits.size >= 24) return null
        val edits = nearest.hits.firstOrNull()?.distance ?: return null
        if (edits !in 1..2 || edits == 2 && raw.length < 6) return null
        var best: String? = null
        var bestCount = 0
        var first = Double.NEGATIVE_INFINITY
        var second = Double.NEGATIVE_INFINITY
        for (hit in nearest.hits) {
            if (hit.distance != edits || hit.count < 3) continue
            val word = dictionary.word(hit.id)
            var measured = word.length == raw.length && word.all(Char::isLowerCase)
            var changes = 0
            var touchCost = 0.0
            if (measured) for (i in raw.indices) {
                val letter = word[i].lowercaseChar().let { if (it == 'ё') 'е' else it }
                if (letter == raw[i]) continue
                val option = taps[i].firstOrNull { it.letter.lowercaseChar() == letter }
                if (option == null || dictionary.adjacentKeys(raw[i], letter) != true) {
                    measured = false
                    break
                }
                changes++
                touchCost += option.distanceSquared
            }
            measured = measured && changes == edits
            val score = ln1p(hit.count.toDouble()) - if (measured) touchCost else 2.8 * edits
            if (score > first) {
                second = first
                first = score
                best = if (measured) word else null
                bestCount = hit.count
            } else second = maxOf(second, score)
        }
        return best?.takeIf { candidate ->
            first - second > 1.45 && dictionary.prefixIds(candidate).none {
                dictionary.characterCount(it) == candidate.length + 1 &&
                    2L * dictionary.frequency(it) >= bestCount
            }
        }
    }

    /** Written reductions can recur in informal corpora. Require a dominant dictionary spelling with the same consonants. */
    fun reducedVowels(raw: String): String? {
        if (raw.length !in 5..12) return null
        val letters = raw.toCharArray()
        var best: String? = null
        var first = 0
        var second = 0
        fun inspect() {
            val word = String(letters)
            val id = dictionary.contextId(word) ?: return
            val count = dictionary.frequency(id)
            if (count > first) { second = first; first = count; best = dictionary.word(id) }
            else second = maxOf(second, count)
        }
        fun restored(c: Char) = when (c) { 'а' -> 'о'; 'и' -> 'е'; else -> c }
        for (i in letters.indices) {
            if (restored(raw[i]) == raw[i]) continue
            letters[i] = restored(raw[i])
            inspect()
            for (j in i + 1 until letters.size) {
                if (restored(raw[j]) == raw[j]) continue
                letters[j] = restored(raw[j])
                inspect()
                letters[j] = raw[j]
            }
            letters[i] = raw[i]
        }
        return best?.takeIf { it.all(Char::isLowerCase) && first >= 25_000 && first > 60L * second }
    }

    /** A missed interior letter can flow into an extra tap beside the next correctly typed letter. */
    fun linkedEdits(raw: String, taps: List<List<TypedLexicon.TapOption>>, nearest: RupPrefixSearch.Result): String? {
        val first = nearest.hits.firstOrNull() ?: return null
        if (!nearest.complete || first.distance != 2 || first.count < 1_500 ||
            first.count < 4L * (nearest.hits.getOrNull(1)?.count ?: 0)) return null
        val word = dictionary.word(first.id)
        if (word.length != raw.length || !word.all(Char::isLowerCase)) return null
        val i = raw.indices.firstOrNull { raw[it] != word[it] } ?: return null
        if (i == 0 || i + 2 >= raw.length || raw[i] != word[i + 1] || raw[i + 1] == word[i + 1] ||
            !raw.regionMatches(i + 2, word, i + 2, raw.length - i - 2) ||
            (dictionary.squaredKeyDistance(raw[i], word[i]) ?: return null) > 4.0) return null
        return word.takeIf { taps.getOrNull(i + 1)?.any { key -> key.letter.lowercaseChar() == word[i + 1] } == true }
    }

    /** Resolve a wrong or extra final tap only when a common spelling leads the alternatives. */
    fun probableEnding(raw: String, history: List<String>, nearest: RupPrefixSearch.Result,
        wider: () -> RupPrefixSearch.Result): String? {
        if (!nearest.complete) return null
        val last = history.lastOrNull()?.let(dictionary::contextId)
        val before = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        var best = -1
        var lead = Double.NEGATIVE_INFINITY
        var runnerUp = Double.NEGATIVE_INFINITY
        for (hit in nearest.hits) {
            if (hit.distance != 1) continue
            val support = last?.let { maxOf(context.correctionSupport(before, it, hit.id),
                conversation?.correctionSupport(before, it, hit.id) ?: 0L) } ?: 0L
            val score = languageScore(hit.count, support)
            if (score > lead) {
                runnerUp = lead
                lead = score
                best = hit.id
            } else runnerUp = maxOf(runnerUp, score)
        }
        if (best < 0 || dictionary.frequency(best) < 3_000) return null
        val word = dictionary.word(best)
        if (raw.length == word.length + 1 && raw.startsWith(TypedLexicon.key(word)) &&
            word.all(Char::isLowerCase) && dictionary.contextId(raw.last().toString()) == null &&
            placeSpellings?.get(raw) == null && nearest.hits.none {
                // The last key may be correct and an earlier key missing.
                it.id != best && it.distance == 1 &&
                    (dictionary.characterCount(it.id) == raw.length + 1 || 8L * it.count >= dictionary.frequency(best))
            }) {
            val alternatives = wider()
            return word.takeIf { alternatives.complete && alternatives.hits.none { hit ->
                hit.distance == 2 && hit.count >= dictionary.frequency(best)
            } }
        }
        if (lead - runnerUp < .85) return null
        return word.takeIf { it.length == raw.length && it.last() != raw.last() && it.all(Char::isLowerCase) &&
            raw.regionMatches(0, it, 0, raw.lastIndex) && dictionary.adjacentKeys(raw.last(), it.last()) == true }
    }

    fun singleEdit(raw: String, history: List<String>, full: Boolean, expired: () -> Boolean): String? {
        val knownPlace = (placeSpellings?.get(raw) ?: placeSpellings?.missingLetter(raw))
            ?.takeIf { dictionary.contextId(it) != null }
        fun knownName() = knownPlace ?: if (raw.length >= 6) dictionary.properNameFromAdjacentFinalKey(raw) else null
        if (!full) return knownName().takeUnless { expired() }
        val last = history.lastOrNull()?.let(dictionary::contextId)
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        val singleEdit = standalone?.replacement(raw, null, false, expired, requireOneEdit = true,
            phoneticSupport = { word ->
                val target = if (last == null) null else dictionary.contextId(word)
                if (last == null || target == null) 0L else maxOf(context.correctionSupport(first, last, target),
                    conversation?.correctionSupport(first, last, target) ?: 0L)
            }, placeSpelling = knownPlace)
        return (singleEdit ?: knownName()).takeUnless { expired() }
    }

    /** Two lateral slips may surround accurate keys. A strong competing one-edit spelling keeps priority. */
    fun lateralPair(raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
        expired: () -> Boolean, incumbent: String? = null): String? {
        val last = history.lastOrNull()?.let(dictionary::contextId)
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        fun score(id: Int) = languageScore(dictionary.frequency(id), if (last == null) 0L else
            maxOf(context.correctionSupport(first, last, id), conversation?.correctionSupport(first, last, id) ?: 0L))
        val rival = incumbent?.let(dictionary::preferredCorrectionId)?.let(::score)
        val paired = if (incumbent == null) lateralPair(raw, 1..1, false, ::score, expired)
            ?: lateralPair(raw, 2..raw.lastIndex, false, ::score, expired) else null
        val proposal = paired ?: lateralPair(raw, 1..raw.lastIndex, true, ::score, expired, rival) ?: return null
        val i = raw.indices.first { raw[it] != proposal[it] }
        // Swapping two adjacent letters is itself a single edit.
        if (i < raw.lastIndex && raw[i] == proposal[i + 1] && raw[i + 1] == proposal[i]) return proposal
        val id = dictionary.preferredCorrectionId(proposal) ?: return null
        val minimum = maxOf(TypedLexicon.MIN_TWO_EDIT_COUNT.toLong(), 4L * dictionary.frequency(id))
        val lead = score(id)
        var competing = false
        var confirmed: String? = null
        // One touch between two intended keys can also produce a much more common word.
        // Commit that longer spelling only if both the contact and the preceding text support it.
        for (j in 1 until raw.lastIndex) {
            if (expired()) return null
            val left = dictionary.horizontalNeighbor(raw[j], -1) ?: continue
            val right = dictionary.horizontalNeighbor(raw[j], 1) ?: continue
            for (letters in listOf("$left$right", "$right$left")) {
                val choice = dictionary.preferredCorrectionId(raw.replaceRange(j, j + 1, letters)) ?: continue
                val freq = dictionary.frequency(choice)
                if (freq < minimum || !dictionary.word(choice).all(Char::isLowerCase)) continue
                competing = true
                val options = taps.getOrNull(j).orEmpty()
                val contact = options.firstOrNull { it.letter.lowercaseChar() == raw[j] } ?: continue
                if (last == null || contact.distanceSquared < .1f) continue
                val nearSide = options.any {
                    val letter = it.letter.lowercaseChar()
                    (letter == left || letter == right) && it.distanceSquared <= .72f &&
                        it.distanceSquared - contact.distanceSquared <= .36f
                }
                val value = score(choice)
                if (!nearSide || value <= languageScore(freq, 0) || value - lead < 1.4) continue
                if (confirmed != null) return null
                confirmed = dictionary.word(choice)
            }
        }
        return (if (competing) confirmed else proposal).takeUnless { expired() }
    }

    fun alignmentCost(raw: String, taps: List<List<TypedLexicon.TapOption>>): RussianTapAlignment {
        val costs = Array(raw.length) { i ->
            val start = (raw[i] - 'а') * 32
            substitution.copyOfRange(start, start + 32).also { row ->
                val options = taps.getOrNull(i).orEmpty()
                val pressed = options.firstOrNull { it.letter.lowercaseChar() == raw[i] }
                if (pressed != null && pressed.distanceSquared >= .1f) for (option in options) {
                    val ch = option.letter.lowercaseChar()
                    if (ch !in 'а'..'я' || ch == raw[i]) continue
                    val delta = (option.distanceSquared - pressed.distanceSquared).coerceAtLeast(0f)
                    if (option.distanceSquared <= .72f && delta <= .36f)
                        row[ch - 'а'] = minOf(row[ch - 'а'], (4 + 12 * delta).roundToInt())
                }
            }
        }
        return RussianTapAlignment(raw, costs, substitution)
    }

    fun confidentAlternative(raw: String, options: List<RussianTapCandidates.Alternative>, neighbor: String?,
        unlikely: Boolean): String? {
        val first = options.firstOrNull()
        if (first == null) {
            if (!unlikely || raw.length !in 9..11 || neighbor == null || raw.length != neighbor.length) return null
            val word = TypedLexicon.key(neighbor)
            val changes = raw.indices.count { raw[it] != word[it] }
            if (changes < 4 || raw.length - changes < 4) return null
            return neighbor.takeIf { raw.regionMatches(0, word, 0, 3) ||
                raw.regionMatches(raw.length - 3, word, word.length - 3, 3) }
        }
        val word = TypedLexicon.key(first.word)
        if (!first.word.all(Char::isLowerCase)) return null
        val lead = first.score - (options.getOrNull(1)?.score ?: Double.NEGATIVE_INFINITY)
        val changed = if (raw.length == word.length) raw.indices.filter { raw[it] != word[it] } else emptyList()
        if (changed.size == 3 && first.cost <= 32 && lead >= 13) {
            val swapped = changed.zipWithNext().any { (a, b) ->
                b == a + 1 && raw[a] == word[b] && raw[b] == word[a] &&
                    changed.all { it == a || it == b || dictionary.adjacentKeys(raw[it], word[it]) == true }
            }
            if (swapped && (raw.length >= 12 || first.count >= if (raw.length >= 8) 30 else 150)) return first.word
        }
        val possibleOmission = changed.size == 1 && options.drop(1).any { it.word.length == raw.length + 1 && it.cost <= 23 }
        if (raw.length >= 10 && changed.size in 1..3 && !possibleOmission && lead >= 16 &&
            changed.all { dictionary.adjacentKeys(raw[it], word[it]) == true }) return first.word
        if (!unlikely) {
            val intactEdge = raw.commonPrefixWith(word).length >= 7 || raw.commonSuffixWith(word).length >= 7
            return first.word.takeIf { raw.length >= 14 && options.size == 1 && changed.size >= 4 &&
                intactEdge && first.cost in 70..90 && first.count >= 5 }
        }
        if (raw.length >= 12) {
            val competingEnding = options.drop(1).any {
                first.score - it.score < 38 && word.commonPrefixWith(TypedLexicon.key(it.word)).length >= maxOf(5, word.length / 2)
            }
            val supported = first.count >= 15 || raw.length >= 14 && options.size == 1 && raw.length == word.length
            return first.word.takeIf { supported && !competingEnding && lead >= 19 && first.cost <= minOf(90, raw.length * 7) }
        }
        if (raw.length != word.length) return null
        if (first.word == neighbor && first.count >= 30 && changed.size >= 2 &&
            lead >= 18 && first.cost <= minOf(47, raw.length * 5)) return first.word
        return null
    }
}
