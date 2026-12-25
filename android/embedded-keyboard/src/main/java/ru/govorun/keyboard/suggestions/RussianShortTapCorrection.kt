// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.util.Locale
import kotlin.math.ln1p

/** Measured short tap errors share word frequencies, corpus evidence and literal-form protection. */
internal class RussianShortTapCorrection(
    private val dictionary: TypedLexicon,
    private val context: RussianWordContext,
    private val conversation: RussianWordContext?,
    private val tables: RussianCorrectionTables,
    private val literalForms: RussianLiteralForms?,
    private val placeSpellings: RussianPlaceSpellings?,
    private val standalone: CenteredRuntime?,
    private val search: RupPrefixSearch,
) {
    fun measuredFallback(surface: String, taps: List<List<TypedLexicon.TapOption>>, previous: String?,
        rapid: Boolean, expired: () -> Boolean): String? {
        val raw = measuredShortWord(surface, taps) ?: return null
        if (expired() || dictionary.contextId(raw) != null || tables.evidence(raw, -1) and 1 != 0 ||
            literalForms?.protects(raw) != false || placeSpellings?.get(raw) != null) return null
        val unseen = raw.length >= 4 && standalone?.attestedSpelling(raw) == false
        if (unseen) dictionary.shortOmission(raw, taps, rapid, expired)?.let { return it }
        if (raw.length !in 3..5 || raw.length <= 4 && literalForms.protectsShort(raw) && !literalForms.isCaseMarked(raw))
            return null
        if (previous != null && conversation != null && surface.all(Char::isLowerCase)) {
            dictionary.contextId(previous)?.let { id ->
                adjacentContextCorrection(dictionary, context, conversation, id, raw, taps, rapid, expired)?.let { return it }
            }
        }
        if (raw.length != 4 || !unseen || expired() || surface.drop(1).any { !it.isLowerCase() } ||
            literalForms.protectsShort(raw) || literalForms.protects(raw, verifyFragments = true)) return null
        return uniqueSlip(raw, taps, expired)
    }

    /** One measured neighbour need not meet the two-edit floor. Still abstain on a credible
     * competing edit, including another adjacent key, a transposition or a missed letter. */
    private fun uniqueSlip(raw: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean): String? {
        val nearby = search.find(raw, 1, 24, 24_000, expired)
        val candidate = dictionary.uniqueAdjacentWord(raw, taps, nearby) ?: return null
        val key = TypedLexicon.key(candidate)
        val i = raw.indices.singleOrNull { raw[it] != key[it] } ?: return null
        if (taps[i].none { it.letter.lowercaseChar() == key[i] } || !dictionary.predictions.allows(candidate) ||
            literalForms?.isCaseMarked(key) != false || standalone?.repeatedlyObserved(key) != true) return null
        val id = dictionary.contextId(key) ?: return null
        if (tables.evidence(key, id) and 1 == 0) return null
        val count = dictionary.frequency(id)
        for (hit in nearby.hits) {
            if (hit.id == id) continue
            val rival = TypedLexicon.key(dictionary.word(hit.id))
            if (rival.length == raw.length) {
                if (hit.count > 4L * count ||
                    hit.count >= MIN_ATTESTED_EDGE_COUNT && raw.indices.count { raw[it] != rival[it] } > 1) return null
            } else {
                if (hit.count >= MIN_NEIGHBOR_FREQUENCY || 2L * hit.count > count) return null
                if (hit.count >= MIN_ATTESTED_EDGE_COUNT && raw.indices.any { j ->
                        j > 0 && raw[j] == raw[j - 1] && raw.removeRange(j, j + 1) == rival }) return null
            }
        }
        return candidate.takeUnless { expired() }
    }

    // Prepared with the dictionary off the input thread. The space key has a 2 ms deadline.
    private val fourLetterIndex = FourLetterTapIndex(dictionary)

    internal fun indexedWord(key: String) = fourLetterIndex.words[key]

    /** Two taps shifted one key in the same direction need not be consecutive.
     * Check both against the measured neighbourhood. A known literal requires
     * independent evidence from the tap positions or the previous word. */
    fun parallelSlips(surface: String, taps: List<List<TypedLexicon.TapOption>>, previous: String?,
        rapid: Boolean, expired: () -> Boolean): ShortNeighborChoice? {
        if (surface.length != 4 || surface.drop(1).any { !it.isLowerCase() } || expired()) return null
        val raw = measuredShortWord(surface, taps) ?: return null
        val literal = fourLetterIndex.words[raw]
        val frequency = literal?.let(dictionary::frequency) ?: 0
        if (frequency >= MIN_ATTESTED_EDGE_COUNT || placeSpellings?.get(raw) != null ||
            literalForms?.protects(raw) != false || literalForms.isCaseMarked(raw) ||
            standalone?.repeatedlyObserved(raw) != false) return null
        val precedingId = previous?.let(dictionary::contextId)
        if (literal != null && attested(precedingId, literal, 1)) return null
        var winner = -1
        var strongest = 0
        var competitor = frequency
        var leaning = false
        val letters = raw.toCharArray()
        for (i in 0..2) for (a in taps[i]) {
            if (expired()) return null
            val left = a.letter.lowercaseChar()
            val direction = dictionary.horizontalNeighborDirection(raw[i], left) ?: continue
            letters[i] = left
            for (j in i + 1..3) {
                val right = dictionary.horizontalNeighbor(raw[j], direction) ?: continue
                val b = taps[j].firstOrNull { it.letter.lowercaseChar() == right } ?: continue
                letters[j] = right
                val id = fourLetterIndex.words[String(letters)]
                letters[j] = raw[j]
                if (id == null || id == winner) continue
                val n = dictionary.frequency(id)
                if (n > strongest) {
                    competitor = maxOf(competitor, strongest)
                    strongest = n
                    winner = id
                    leaning = a.distanceSquared <= .8f && b.distanceSquared <= .8f
                } else competitor = maxOf(competitor, n)
            }
            letters[i] = raw[i]
        }
        if (strongest < MIN_TARGET || strongest < 16L * competitor || expired()) return null
        val word = dictionary.word(winner)
        if (!word.all(Char::isLowerCase) || !dictionary.predictions.allows(word)) return null
        // Never displace a plausible single-key explanation, including a different ending.
        for (i in raw.indices) for (option in taps[i]) {
            val alt = option.letter.lowercaseChar()
            if (alt == raw[i]) continue
            val other = fourLetterIndex.words[raw.replaceRange(i, i + 1, alt.toString())] ?: continue
            if (dictionary.frequency(other) * 16L > strongest) return null
        }
        val recognized = literal != null || tables.evidence(raw, -1) and 1 != 0 || standalone.attestedSpelling(raw)
        val supported = attested(precedingId, winner, 24)
        val automatic = if (recognized) strongest >= 1000L * maxOf(frequency, 1) &&
            (supported || rapid && leaning) else !fourLetterIndex.hasCloserWord(raw) || supported || rapid && leaning
        return ShortNeighborChoice(word, automatic).takeUnless { expired() }
    }

    /** Two neighboring presses can both land in the centers of unintended keys. */
    fun consecutiveSlips(raw: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean): String? {
        if (raw.length != 4 || measuredShortWord(raw, taps) == null || fourLetterIndex.hasCloserWord(raw)) return null
        val options = taps.mapIndexed { index, samples ->
            samples.map { it.letter.lowercaseChar() }.distinct().filter {
                it != raw[index] && dictionary.adjacentKeys(raw[index], it) == true
            }
        }
        val letters = raw.toCharArray()
        var winner: String? = null
        for (first in 0 until raw.lastIndex) for (second in first + 1..raw.lastIndex) {
            if (expired()) return null
            for (left in options[first]) for (right in options[second]) {
                letters[first] = left
                letters[second] = right
                val id = fourLetterIndex.words[String(letters)] ?: continue
                val count = dictionary.frequency(id)
                val spelling = dictionary.word(id)
                if (count < MIN_ATTESTED_EDGE_COUNT && spelling.first().isUpperCase()) continue
                // Two plausible spellings leave the intended word unclear, including nonconsecutive slips.
                if (winner != null || second != first + 1 || count < MIN_TARGET)
                    return null
                winner = spelling.takeIf { it.all(Char::isLowerCase) } ?: return null
            }
            letters[first] = raw[first]
            letters[second] = raw[second]
        }
        return winner
    }

    private val longerOmissions = HashMap<String, Int>()
    private val omissionRivals = IntArray(32 * 32)
    private fun pairIndex(first: Char, last: Char) = (first - 'а') * 32 + (last - 'а')

    private val twoLetterWords = buildMap<String, Int> {
        for (id in 0 until dictionary.size) {
            val length = dictionary.characterCount(id)
            if (length !in 2..5) continue
            val count = dictionary.frequency(id)
            val surface = dictionary.word(id)
            if (length in 3..5) fourLetterIndex.add(surface, id)
            if (length >= 4 && count < (if (length == 4) COMMON_SHORT_WORD else MIN_TARGET) / EDIT_MARGIN) continue
            if (length >= 4) {
                val word = TypedLexicon.key(surface)
                for (i in word.indices) {
                    val shortened = word.removeRange(i, i + 1)
                    if (count > (longerOmissions[shortened] ?: 0)) longerOmissions[shortened] = count
                }
                continue
            }
            if (length == 2) {
                val word = surface.lowercase(Locale.ROOT)
                if (count > (get(word)?.let(dictionary::frequency) ?: 0)) put(word, id)
            } else {
                val word = TypedLexicon.key(surface)
                if (word.length != 3 || word.any { it !in 'а'..'я' }) continue
                // Each in-order pair can also mean this word with one missed tap.
                for (first in 0..1) for (second in first + 1..2) {
                    val index = pairIndex(word[first], word[second])
                    omissionRivals[index] = maxOf(omissionRivals[index], count)
                }
            }
        }
    }

    private fun attested(previous: Int?, target: Int, minimum: Int) = previous != null &&
        (context.attestsPair(previous, target, minimum) || conversation?.attestsPair(previous, target, minimum) == true)

    fun twoLetters(surface: String, raw: String, history: List<String>,
        neighbors: List<Char?>, taps: List<List<TypedLexicon.TapOption>>, rapidPair: Boolean): String? {
        if (neighbors.size != raw.length || surface.last().isUpperCase()) return null
        val literal = if ('е' in raw) dictionary.contextId(raw) else twoLetterWords[raw]
        val inputCount = literal?.let(dictionary::frequency) ?: 0
        if (inputCount >= TypedLexicon.MIN_TWO_EDIT_COUNT) return null
        if (literal == null && tables.evidence(raw, -1) and 1 != 0) return null
        val previous = history.lastOrNull()?.let(dictionary::contextId)
        fun pairs(target: Int) = previous?.let { context.count(it, target) } ?: 0
        val edge = dictionary.touchNeighborWord(raw, neighbors)?.lowercase(Locale.ROOT)?.let(twoLetterWords::get)
        if (edge != null && dictionary.word(edge).all(Char::isLowerCase)) {
            val supported = pairs(edge) >= 3
            val minimum = if (supported) TypedLexicon.MIN_TWO_EDIT_COUNT else 100_000
            if ((literal == null || (supported && pairs(literal) == 0)) &&
                dictionary.frequency(edge) >= maxOf(minimum, 20 * inputCount)) return dictionary.word(edge)
        }
        if (taps.size != raw.length) return null
        // A literal abbreviation needs strong positive evidence for the neighbor and none for itself.
        if (literal != null && (previous == null || literalForms?.isCaseMarked(raw) != true ||
                attested(previous, literal, 1))) return null

        // With no edge tap or supporting context, require a quick pair. A centered tap
        // also needs a very common horizontal alternative at the start of a phrase.
        var winner: Int? = null
        var ambiguous = false
        var dominant: Int? = null
        var firstCount = 0
        var secondCount = 0
        for ((index, options) in taps.withIndex()) {
            val pressed = raw[index]
            val distance = options.firstOrNull { it.letter.lowercaseChar() == pressed }?.distanceSquared ?: continue
            for (option in options) {
                val letter = option.letter.lowercaseChar()
                if (letter == pressed || dictionary.adjacentKeys(pressed, letter) != true) continue
                val close = option.distanceSquared - distance <= .65f
                val horizontal = dictionary.horizontalNeighborDirection(pressed, letter) != null
                val target = twoLetterWords[raw.replaceRange(index, index + 1, letter.toString())] ?: continue
                val count = dictionary.frequency(target)
                if (count > firstCount) {
                    secondCount = firstCount
                    firstCount = count
                    dominant = target.takeIf { dictionary.word(it).all(Char::isLowerCase) }
                } else if (count > secondCount) secondCount = count
                if (!close && !horizontal || count < 100_000 || !dictionary.word(target).all(Char::isLowerCase)) continue
                if (literal != null && (count < 128L * inputCount || !attested(previous, target, 24))) continue
                val supported = literal != null || pairs(target) >= 3 ||
                    previous?.let { (conversation?.count(it, target) ?: 0) >= 3 } == true
                if (!supported && !rapidPair) continue
                if (!close && !supported && (history.isNotEmpty() || count < 1_000_000)) continue
                if (winner != null && winner != target) ambiguous = true
                winner = target
            }
        }
        if (!ambiguous && winner != null) return dictionary.word(winner)
        // For a short unrecognized word, compare all measured alternatives even when the exact
        // preceding pair has fallen outside the stored n-grams. Keep abbreviations in the literal path.
        val best = dominant ?: return null
        if (!surface.all(Char::isLowerCase) || !rapidPair || previous == null || literal != null ||
            literalForms?.protectsShort(raw) != false || raw.any { it !in 'а'..'я' }) return null
        val transposition = twoLetterWords[raw.reversed()]?.takeUnless { it == best }?.let(dictionary::frequency) ?: 0
        val rival = maxOf(secondCount, transposition, omissionRivals[pairIndex(raw[0], raw[1])])
        val direct = attested(previous, best, 24)
        if (firstCount < (if (direct) 4L else 16L) * rival) return null
        if (direct || attested(previous, best, 1)) return dictionary.word(best)
        val observedLiteral = standalone?.repeatedlyObserved(raw) != false
        if (firstCount < 200_000 || observedLiteral && firstCount < 128L * rival) return null
        if (!context.hasFollowing(previous) && (observedLiteral || raw[0] != raw[1])) return null
        return dictionary.word(best)
    }

    /** Fast space presses can arrive before the complete decoder has a result. Compare only the
     * measured neighboring letters, while considering inserted, repeated, missing and swapped taps. */
    fun singleSlip(surface: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean): String? {
        if (surface.length != 3 || taps.size != 3 || surface.drop(1).any { !it.isLowerCase() } || expired()) return null
        val raw = TypedLexicon.key(surface)
        if (raw.any { it !in 'а'..'я' } || dictionary.contextId(raw) != null || literalForms?.protectsShort(raw) != false ||
            tables.evidence(raw, -1) and 1 != 0 || standalone?.attestedSpelling(raw) != false || placeSpellings?.get(raw) != null) return null
        var winner = -1
        var best = 0
        var second = 0
        var otherEdit = longerOmissions[raw] ?: 0
        var plausiblePositions = 0
        var nearBorder = false
        for (i in raw.indices) {
            if (expired()) return null
            val pressed = taps[i].firstOrNull { it.letter.lowercaseChar() == raw[i] } ?: return null
            val shorter = dictionary.contextId(raw.removeRange(i, i + 1))?.let(dictionary::frequency) ?: 0
            if (i > 0 && raw[i] == raw[i - 1] && shorter >= 1_000) return null
            // An extra isolated tap is less likely than a duplicated letter or a transposition.
            otherEdit = maxOf(otherEdit, shorter / 2)
            if (i > 0 && raw[i] != raw[i - 1]) {
                val swapped = raw.replaceRange(i - 1, i + 1, raw[i].toString() + raw[i - 1])
                otherEdit = maxOf(otherEdit, dictionary.contextId(swapped)?.let(dictionary::frequency) ?: 0)
            }
            for (tap in taps[i]) {
                val letter = tap.letter.lowercaseChar()
                if (letter == raw[i] || dictionary.adjacentKeys(raw[i], letter) != true) continue
                val id = dictionary.contextId(raw.replaceRange(i, i + 1, letter.toString())) ?: continue
                val count = dictionary.frequency(id)
                if (count >= COMMON_SHORT_WORD / EDIT_MARGIN) plausiblePositions = plausiblePositions or (1 shl i)
                if (count > best) {
                    nearBorder = tap.distanceSquared - pressed.distanceSquared <= .36f
                    second = best
                    best = count
                    winner = id
                } else second = maxOf(second, count)
            }
        }
        // Several believable positions at key centers leave the location of the slip unresolved.
        if (!nearBorder && Integer.bitCount(plausiblePositions) > 1) return null
        if (best < COMMON_SHORT_WORD || second >= COMMON_SHORT_WORD || best < 16L * second ||
            best < EDIT_MARGIN.toLong() * otherEdit || expired()) return null
        return dictionary.word(winner).takeIf { it.all(Char::isLowerCase) }
    }

    /** A corpus entry with a floor count can still be a mistyped short word. */
    fun lateralSlip(raw: String, taps: List<List<TypedLexicon.TapOption>>, history: List<String>,
        prediction: String?, expired: () -> Boolean): String? {
        if (taps.size != raw.length || taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == raw[i] } }) return null
        val literal = dictionary.contextId(raw)
        val inputCount = literal?.let(dictionary::frequency) ?: 0
        if (inputCount > 500 || placeSpellings?.get(raw) != null) return null
        val marked = literalForms?.protectsShort(raw) != false
        if (marked && literalForms?.isCaseMarked(raw) != true) return null
        val established = inputCount > 2 || literal != null && dictionary.word(literal) != raw ||
            tables.evidence(raw, literal ?: -1) and 1 != 0 || standalone?.repeatedlyObserved(raw) != false
        if (established && (!marked || history.isEmpty())) return null
        val previousWord = history.lastOrNull()
        val previous = previousWord?.let(dictionary::contextId)
        if (literal != null && previous != null && attested(previous, literal, 1)) return null

        var winner: Int? = null
        var best = 0
        var runnerUp = 0
        var supported: Int? = null
        for (i in raw.indices) {
            if (expired()) return null
            for (option in taps[i]) {
                val other = option.letter.lowercaseChar()
                if (other == raw[i] || dictionary.adjacentKeys(raw[i], other) != true) continue
                val spelling = raw.replaceRange(i, i + 1, other.toString())
                val id = dictionary.contextId(spelling) ?: continue
                val count = dictionary.frequency(id)
                if (marked && count >= 1_000 && dictionary.word(id) == spelling && attested(previous, id, 24)) {
                    if (supported != null && supported != id) return null
                    supported = id
                }
                if (count > best) {
                    runnerUp = best
                    best = count
                    winner = id.takeIf { dictionary.horizontalNeighborDirection(raw[i], other) != null &&
                        dictionary.word(id) == spelling && tables.evidence(spelling, id) and 1 != 0 }
                } else if (count > runnerUp) runnerUp = count
            }
        }
        val id = winner?.takeIf { best >= TypedLexicon.MIN_TWO_EDIT_COUNT && best >= 16L * runnerUp } ?: return null
        val target = dictionary.word(id)
        if (supported != null && supported != id) return null
        if (marked && history.isEmpty() && prediction != target) return null
        if (marked && previous != null && supported == null && inputCount == 0 && literalForms != null &&
            best >= 20_000 && best >= 32L * runnerUp) {
            val rareFamily = literalForms.hasRareFamily(raw)
            if ((rareFamily || literalForms.hasOnlyObliqueReadings(raw)) &&
                (rareFamily && attested(previous, id, 1) ||
                    context.supportsLowercaseContinuation(previous, literalForms, needsSubject = !rareFamily)) &&
                !expired()) return target
        }
        if (marked && supported == null) {
            // Unknown or abbreviated preceding text cannot supply dependable context.
            if (established || previous != null && !(previousWord.length == 2 && previousWord.all(Char::isLowerCase) &&
                    literalForms?.isCaseMarked(previousWord) == true)) return null
        }
        if (established && best < 128L * inputCount) return null
        return target.takeUnless { expired() }
    }

    /** Compare a nearby key with other nearby keys, the literal, and a missing or extra tap. */
    fun dominantNeighbor(raw: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
        expired: () -> Boolean): String? {
        if (raw.length !in 2..4 || history.isEmpty() || taps.size != raw.length ||
            raw.any { it !in 'а'..'я' } || expired()) return null
        val forms = literalForms ?: return null
        val original = dictionary.contextId(raw)
        val inputCount = original?.let(dictionary::frequency) ?: 0
        if (inputCount > 500 || placeSpellings?.get(raw) != null) return null
        val previous = history.last().let(dictionary::contextId)
        if (original != null && attested(previous, original, 1)) return null

        var best = -1
        var frequency = 0
        var runnerUp = 0
        var contextual = -1
        var pairCount = 0
        var secondPairCount = 0
        for (i in raw.indices) {
            if (taps[i].none { it.letter.lowercaseChar() == raw[i] } || expired()) return null
            for (option in taps[i]) {
                val letter = option.letter.lowercaseChar()
                if (letter == raw[i] || dictionary.adjacentKeys(raw[i], letter) != true) continue
                val candidate = dictionary.contextId(raw.replaceRange(i, i + 1, letter.toString())) ?: continue
                if (candidate == best) continue
                val count = dictionary.frequency(candidate)
                if (previous != null && count >= MIN_TARGET / 4 && dictionary.word(candidate).all(Char::isLowerCase)) {
                    val pair = maxOf(context.count(previous, candidate), conversation?.count(previous, candidate) ?: 0)
                    if (pair > pairCount) {
                        secondPairCount = pairCount
                        pairCount = pair
                        contextual = candidate
                    } else secondPairCount = maxOf(secondPairCount, pair)
                }
                if (count > frequency) {
                    runnerUp = frequency
                    best = candidate
                    frequency = count
                } else runnerUp = maxOf(runnerUp, count)
            }
        }
        if (frequency < MIN_TARGET) return null
        val contextualWinner = pairCount >= 128 && pairCount >= 4L * secondPairCount &&
            dictionary.frequency(contextual) >= 128L * inputCount
        if (!contextualWinner && frequency < 16L * maxOf(inputCount, runnerUp)) return null

        var rival = if (raw.length == 2) omissionRivals[pairIndex(raw[0], raw[1])] else longerOmissions[raw] ?: 0
        for (i in raw.indices) {
            if (i > 0 && raw[i - 1] != raw[i]) {
                val swap = raw.replaceRange(i - 1, i + 1, raw[i].toString() + raw[i - 1])
                rival = maxOf(rival, dictionary.contextId(swap)?.let(dictionary::frequency) ?: 0)
            }
            if (raw.length > 2 || i > 0 && raw[i] == raw[i - 1]) {
                val shorter = dictionary.contextId(raw.removeRange(i, i + 1))?.let(dictionary::frequency) ?: 0
                if (i > 0 && raw[i] == raw[i - 1] && shorter >= 1_000) return null
                rival = maxOf(rival, shorter)
            }
        }
        if (expired()) return null
        if (contextualWinner) return dictionary.word(contextual)
        val word = dictionary.word(best)
        if (!word.all(Char::isLowerCase) || contextual >= 0 && contextual != best && pairCount >= 24) return null
        if (frequency >= 128L * inputCount && attested(previous, best, 24)) return word

        val prior = standalone?.spellingPrior(raw) ?: return null
        if (prior.corpus >= ln1p(2.0)) return null
        val marked = forms.isCaseMarked(raw)
        val rareFamily = marked && forms.hasRareFamily(raw)
        val originalWord = original?.let(dictionary::word)
        if (raw.length == 2) {
            if (previous == null || originalWord != null && originalWord != raw || frequency < 16L * rival) return null
            if (!forms.protectsShort(raw) && inputCount <= 64 && prior.conversation < ln1p(512.0)) return word
            return word.takeIf { rareFamily && prior.conversation < ln1p(128.0) &&
                frequency >= 64L * maxOf(runnerUp, rival) && !context.hasEstablishedFollowers(previous) }
        }
        if (frequency < EDIT_MARGIN.toLong() * rival || prior.conversation >= ln1p(128.0) || inputCount > 64) return null
        if (originalWord != null && originalWord != raw && (!rareFamily || prior.reference > 0)) return null
        if (forms.protectsShort(raw) && (!marked || !rareFamily && forms.hasOnlyObliqueReadings(raw))) return null
        return word
    }

    private companion object {
        const val MIN_TARGET = 20_000
        const val COMMON_SHORT_WORD = MIN_TARGET / 4
        const val EDIT_MARGIN = 8
    }
}
