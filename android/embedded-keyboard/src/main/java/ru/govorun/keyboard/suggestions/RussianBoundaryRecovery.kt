// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln
import kotlin.math.ln1p

/** Consider corpus-attested word boundaries in spellings absent from the vocabulary. */
internal class RussianBoundaryRecovery(
    private val dictionary: TypedLexicon,
    private val context: RussianWordContext,
    private val conversation: RussianWordContext?,
    private val search: RupPrefixSearch,
    private val isSeparatedNegative: (String) -> Boolean,
    private val unlistedFragment: (String) -> Boolean,
    private val plausibleOneKeyEdit: (String, String) -> Boolean,
) {
    fun addressSpaceSplit(surface: String, cases: RussianCaseCompletions?, grammar: RussianBoundaryGrammar?,
        expired: () -> Boolean): String? {
        if (grammar == null || cases == null) return null
        val raw = TypedLexicon.key(surface)
        if (raw.length !in 5..24 || raw.any { it !in 'а'..'я' }) return null
        val address = directAddress(raw, cases, grammar, expired) ?: return null
        if (!unlistedFragment(raw)) return null
        val competing = search.find(raw, 1, 16, 8_000, expired)
        if (!competing.complete || expired() || competing.hits.any {
                it.count >= 3 && plausibleOneKeyEdit(raw, TypedLexicon.key(dictionary.word(it.id)))
            }) return null
        return if (address.nameFirst) address.name + " " + surface.substring(address.cut)
            else surface.substring(0, address.cut) + " " + address.name
    }

    fun grammaticalCorrection(
        surface: String, cases: RussianCaseCompletions?, grammar: RussianBoundaryGrammar?,
        expired: () -> Boolean, wholeWord: (() -> String?)? = null,
    ): String? {
        val raw = TypedLexicon.key(surface)
        if (expired() || raw.length !in 4..24 || raw.any { it !in 'а'..'я' } ||
            !unlistedFragment(raw)) return null
        val cut = grammaticalCut(raw, cases, grammar, expired) ?: return null
        val competing = search.find(raw, 1, 16, 8_000, expired)
        if (!competing.complete || expired()) return null
        val tail = raw.substring(cut.index)
        if (competing.hits.any { hit ->
                val spelling = TypedLexicon.key(dictionary.word(hit.id))
                // A governing preposition or an agreeing pronoun also competes with the bare second word.
                !(cut.keepsPrefix && cut.second == null && spelling == tail) &&
                    hit.count >= 3 && plausibleOneKeyEdit(raw, spelling)
            } || expired()) return null
        // A rare spelling alone cannot veto a missing space. For an unattested
        // pair with a weak tail, require the normal tap ranker to pick that
        // same whole word. Abstention keeps the original grammatical split.
        if (wholeWord != null && cut.index == 1 && cut.second == null) {
            val alternative = competing.hits.firstOrNull { hit ->
                if (hit.count >= 3) return@firstOrNull false
                val word = TypedLexicon.key(dictionary.word(hit.id))
                word.length == raw.length && word.first() == raw.first() && plausibleOneKeyEdit(raw, word)
            }
            if (alternative != null && !strongPair(raw.take(1), tail)) {
                val proposed = wholeWord()
                if (expired()) return null
                if (proposed != null && TypedLexicon.key(proposed) == TypedLexicon.key(dictionary.word(alternative.id)))
                    return proposed
            }
        }
        return buildString {
            append(surface, 0, cut.index)
            append(' ')
            val second = cut.second
            if (second != null) {
                append(surface, cut.index, second)
                append(' ')
            }
            append(surface, second ?: cut.index, surface.length)
        }
    }

    private fun strongPair(left: String, right: String): Boolean {
        if (commonPart(right, minimum = 150) != null) return true
        val first = dictionary.contextId(left) ?: return false
        val second = dictionary.contextId(right) ?: return false
        return context.count(first, second) > 0 || (conversation?.count(first, second) ?: 0) > 0
    }

    data class Exact(val text: String, val legacy: Boolean)

    /** Recover a high-confidence split vetoed in isolation only if both corpora support that phrase. */
    fun commonStandalonePhrase(raw: String, candidate: String): Boolean {
        val dialog = conversation ?: return false
        val parts = candidate.split(' ')
        if (parts.size !in 2..3) return false
        val joined = parts.joinToString("") { TypedLexicon.key(it) }
        if (joined.length != raw.length) return false
        val edits = raw.indices.count { raw[it] != joined[it] }
        if (edits > 1) return false
        val ids = parts.map { dictionary.contextId(it) ?: return false }
        fun support(corpus: RussianWordContext) = corpus.count(ids.first(), ids.last(), ids.getOrNull(1).takeIf { ids.size == 3 })
        return if (edits == 0) support(context) >= 100 && support(dialog) >= 4
            else support(context) >= 1_000 && support(dialog) >= 100
    }

    fun supportedByPrevious(previous: Int?, split: Exact): Boolean {
        previous ?: return false
        val first = dictionary.contextId(split.text.substringBefore(' ')) ?: return false
        return context.count(previous, first) > 0 || (conversation?.count(previous, first) ?: 0) > 0
    }

    fun exact(surface: String, raw: String, last: Int?, expired: () -> Boolean): Exact? {
        val legacy = RussianBoundaryChoices()
        val alternatives = RussianBoundaryChoices()
        val ends = arrayOfNulls<Int>(raw.length)
        for (cut in 1 until raw.length) {
            if (expired()) return null
            ends[cut] = dictionary.contextId(raw.substring(cut))
        }
        for (cut in 1 until raw.length) {
            if (expired()) return null
            val first = dictionary.contextId(raw.substring(0, cut)) ?: continue
            ends[cut]?.let { second ->
                val text = surface.substring(0, cut) + " " + surface.substring(cut)
                val pair = context.count(first, second)
                val old = maxOf(pair.toLong(), 4L * (last?.let { context.count(it, second, first) } ?: 0))
                val association = 16.0 * pair / context.precedingCount(second).coerceAtLeast(1)
                if (old >= 100) {
                    val frequency = minOf(dictionary.frequency(first), dictionary.frequency(second))
                    legacy.add(text, ln1p(old.toDouble()) - .75 * ln1p(frequency.toDouble()) + .5 * ln1p(association))
                }
                if (raw.length <= MAX_RECOVERY_LENGTH)
                    considerPair(alternatives, text, first, second, last, edited = false)
            }
            if (raw.length > MAX_RECOVERY_LENGTH) continue
            for (middle in cut + 1 until raw.length) {
                if (expired()) return null
                val third = ends[middle] ?: continue
                val second = dictionary.contextId(raw.substring(cut, middle)) ?: continue
                val support = tripleSupport(first, second, third)
                if (support >= 1.0) {
                    val text = surface.substring(0, cut) + " " + surface.substring(cut, middle) + " " + surface.substring(middle)
                    alternatives.add(text, ln1p(support))
                }
            }
        }
        if (expired()) return null
        legacy.winner(MINIMUM_LEGACY_SCORE, ln(3.0))?.let { return Exact(it, true) }
        return alternatives.winner(0.0, MINIMUM_GAP)?.let { Exact(it, false) }
    }

    /** A pruned pair can still consist of two independently common words with one possible cut. */
    fun commonWordCut(raw: String, expired: () -> Boolean): Int? =
        uniqueCommonCut(raw, expired)?.takeUnless { productiveCompoundHead(raw.substring(0, it), expired) || expired() }

    fun manualVerbCut(raw: String, grammar: RussianBoundaryGrammar, expired: () -> Boolean): Int? {
        val cut = uniqueCommonCut(raw, expired) ?: return null
        val first = commonPart(raw.substring(0, cut)) ?: return null
        return cut.takeIf { grammar.isFiniteVerb(first) && !expired() }
    }

    private fun uniqueCommonCut(raw: String, expired: () -> Boolean): Int? {
        if (raw.length < 8) return null
        var cut: Int? = null
        for (i in 2..raw.length - 2) {
            if (expired()) return null
            val left = commonPart(raw.substring(0, i)) ?: continue
            val right = commonPart(raw.substring(i)) ?: continue
            if (cut != null || i < 4 || raw.length - i < 4 ||
                minOf(dictionary.frequency(left), dictionary.frequency(right)) < 150) return null
            cut = i
        }
        return cut
    }

    data class GrammaticalCut(val index: Int, val keepsPrefix: Boolean, val second: Int? = null)

    data class Address(val cut: Int, val nameFirst: Boolean, val name: String)

    fun directAddress(raw: String, cases: RussianCaseCompletions, grammar: RussianBoundaryGrammar,
        expired: () -> Boolean): Address? {
        var cut = -1
        var first = -1
        var second = -1
        for (i in 2..raw.length - 2) {
            if (expired()) return null
            val left = dictionary.contextId(raw.substring(0, i)) ?: continue
            val right = dictionary.contextId(raw.substring(i)) ?: continue
            if (minOf(dictionary.frequency(left), dictionary.frequency(right)) < 30 ||
                !dictionary.predictions.allows(dictionary.word(left)) ||
                !dictionary.predictions.allows(dictionary.word(right))) continue
            if (cut >= 0) return null
            cut = i
            first = left
            second = right
        }
        if (cut < 0 || expired()) return null
        val name = when {
            grammar.isInterjection(first) && cases.isUnambiguousGivenName(second) -> second
            grammar.isInterjection(second) && cases.isUnambiguousGivenName(first) -> first
            else -> return null
        }
        return Address(cut, name == first, dictionary.word(name).replaceFirstChar(Char::uppercase))
    }

    fun grammaticalCut(raw: String, cases: RussianCaseCompletions?, grammar: RussianBoundaryGrammar?,
        expired: () -> Boolean): GrammaticalCut? {
        if (cases == null && grammar == null) return null
        var cut: GrammaticalCut? = null
        for (i in 1..raw.length - 3) {
            if (expired()) return null
            val left = commonPart(raw.substring(0, i), minimum = 16) ?: continue
            val right = commonPart(raw.substring(i), minimum = 16) ?: continue
            val preposition = cases?.prepositionGoverns(left, right) == true
            val agrees = i >= 3 && (cases?.modifierAgreesWithNoun(left, right) == true ||
                grammar?.subjectAgreesWithVerb(left, right) == true)
            val speaker = grammar?.speakerAgreesWithVerb(left, right) == true
            val modifiesVerb = i >= 4 && grammar?.isAdverb(left) == true && grammar.verbMask(right) != 0
            if (!preposition && !agrees && !speaker && !modifiesVerb) continue
            if (cut != null) return null
            // Adverbs may also start compounds such as "долгожитель". The finite verb,
            // not the productivity of the prefix, is the evidence for this boundary.
            cut = GrammaticalCut(i, keepsPrefix = preposition || speaker || modifiesVerb)
        }
        if (cut != null)
            return cut.takeUnless {
                !it.keepsPrefix && productiveCompoundHead(raw.substring(0, it.index), expired) || expired()
            }
        return grammaticalTriple(raw, cases, grammar, expired)
    }

    private fun grammaticalTriple(raw: String, cases: RussianCaseCompletions?, grammar: RussianBoundaryGrammar?,
        expired: () -> Boolean): GrammaticalCut? {
        if (raw.length < 8) return null
        val tails = Array(raw.length - 2) { i -> commonPart(raw.substring(i)) }
        var cut: GrammaticalCut? = null
        for (i in 1..raw.length - 4) {
            val first = commonPart(raw.substring(0, i)) ?: continue
            val subject = grammar?.isSubject(first) == true
            val imperative = grammar?.isImperative(first) == true
            val governed = RussianCaseGovernment.governed(dictionary.word(first)) and RussianCaseGovernment.NOMINATIVE.inv()
            if (!subject && !imperative && governed == 0) continue
            for (j in i + 1..raw.length - 3) {
                if (expired()) return null
                val third = tails[j] ?: continue
                val second = commonPart(raw.substring(i, j)) ?: continue
                val nounPhrase = governed != 0 && cases?.modifierAgreesWithNoun(second, third, governed) == true
                val location = subject && raw.length - j >= 4 && cases?.locationPrepositionGoverns(second, third) == true
                val destination = imperative && cases?.prepositionGoverns(second, third) == true
                val predicate = subject && grammar?.subjectAgreesWithVerb(first, third) == true &&
                    (grammar.isAdverb(second) || j - i == 2 && isSeparatedNegative(raw.substring(i)))
                if (!nounPhrase && !location && !destination && !predicate) continue
                if (cut != null) return null
                cut = GrammaticalCut(i, keepsPrefix = nounPhrase, second = j)
            }
        }
        return cut?.takeUnless {
            !it.keepsPrefix && it.index >= 4 && productiveCompoundHead(raw.substring(0, it.index), expired) || expired()
        }
    }

    private fun commonPart(spelling: String, minimum: Int = 30): Int? {
        val id = dictionary.preferredCorrectionId(spelling) ?: return null
        return id.takeIf { dictionary.frequency(it) >= minimum &&
            dictionary.word(it).all(Char::isLowerCase) && dictionary.predictions.allows(spelling) }
    }

    /** A productive first element can start new compounds that are absent from the vocabulary. */
    internal fun productiveCompoundHead(head: String, expired: () -> Boolean): Boolean {
        var matches = 0
        var previousTail = ""
        val ids = dictionary.prefixIds(head)
        for (id in ids.first..minOf(ids.last, ids.first + 159)) {
            if (expired()) return true
            if (dictionary.characterCount(id) < head.length + 3 || dictionary.frequency(id) < 3) continue
            val word = dictionary.word(id)
            if (!word.all(Char::isLowerCase)) continue
            val tail = TypedLexicon.key(word.substring(head.length))
            if (tail == previousTail || commonPart(tail) == null) continue
            previousTail = tail
            if (++matches >= 2) return true
        }
        return false
    }

    /** Back off to the preceding word when a valid two-word sequence has been pruned from the phrase table. */
    fun contextualSplit(surface: String, raw: String, previous: Int, expired: () -> Boolean): String? {
        var splitAt = -1
        var first = -1
        for (cut in 3..(raw.length - 3)) {
            if (expired()) return null
            val left = dictionary.preferredCorrectionId(raw.substring(0, cut)) ?: continue
            val right = dictionary.preferredCorrectionId(raw.substring(cut)) ?: continue
            if (minOf(dictionary.frequency(left), dictionary.frequency(right)) < 1_500 ||
                !dictionary.word(left).all(Char::isLowerCase) || !dictionary.word(right).all(Char::isLowerCase)) continue
            if (splitAt >= 0) return null
            splitAt = cut
            first = left
        }
        if (splitAt < 0 || expired()) return null
        if (maxOf(context.count(previous, first), conversation?.count(previous, first) ?: 0) < 64) return null
        return surface.substring(0, splitAt) + " " + surface.substring(splitAt)
    }

    fun edited(surface: String, raw: String, last: Int?, recoverTriples: Boolean,
        taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean): String? {
        if (raw.length !in 6..MAX_RECOVERY_LENGTH) return null
        val choices = RussianBoundaryChoices()
        for (cut in 2..raw.length - 2) {
            if (expired()) return null
            val left = raw.substring(0, cut)
            val right = raw.substring(cut)
            val first = dictionary.contextId(left)
            val second = dictionary.contextId(right)
            if (first != null && right.length >= 3) {
                val followers = context.following(first).keys + conversation?.following(first).orEmpty().keys
                for (word in followers) {
                    if (expired()) return null
                    val spelling = dictionary.word(word)
                    if (oneEdit(right, TypedLexicon.key(spelling))) {
                        considerPair(choices, surface.substring(0, cut) + " " + spelling, first, word, last, edited = true)
                    }
                }
            }
            if (second != null && left.length >= 3) {
                val result = search.find(left, 1, 16, 3500, expired)
                if (!result.complete) continue
                for (hit in result.hits) {
                    val spelling = dictionary.word(hit.id)
                    considerPair(choices, spelling + " " + surface.substring(cut), hit.id, second, last, edited = true)
                }
            }
        }
        if (expired()) return null
        return choices.winner(0.0, MINIMUM_GAP) ?: choices.nearbyWinner(raw, taps, MINIMUM_GAP) ?:
            if (recoverTriples) editedTriple(raw, expired) else null
    }

    data class EditedPair(val text: String, val supportedByContext: Boolean)

    /** One exact word anchors the search for a typo on the other side of a missing space. */
    fun editedPair(surface: String, raw: String, last: Int?, expired: () -> Boolean): EditedPair? {
        val choices = RussianBoundaryChoices()
        val attested = mutableSetOf<String>()
        val supported = mutableSetOf<String>()
        var visits = 12_000
        fun consider(typo: String, literal: Int?, anchor: Int, correctLeft: Boolean): Boolean {
            if (expired()) return false
            val anchorLength = raw.length - typo.length
            val anchorCount = dictionary.frequency(anchor)
            val anchorText = dictionary.word(anchor)
            if (typo.length < 2 || anchorCount < 80 || !anchorText.all(Char::isLowerCase) ||
                !dictionary.predictions.allows(anchorText)) return true
            if (visits == 0) return false
            val result = search.find(typo, 1, 16, visits, expired)
            if (!result.complete) return false
            visits -= result.visited
            for (hit in result.hits) {
                if (hit.distance != 1 || hit.count < 80) continue
                val spelling = dictionary.word(hit.id)
                if (!spelling.all(Char::isLowerCase) || !dictionary.predictions.allows(spelling)) continue
                val first = if (correctLeft) hit.id else anchor
                val second = if (correctLeft) anchor else hit.id
                val support = pairSupport(first, second, last)
                // Independent lexical evidence can suggest a phrase that was pruned from the context model.
                val shortOmission = typo.length == 2 && spelling.length == 3 && hit.count >= 20_000
                if (literal != null && (!shortOmission || hit.count < 32L * dictionary.frequency(literal))) continue
                if (support < 2.0 && (anchorLength < 4 || anchorCount < 250 ||
                        !shortOmission && (typo.length < 5 || hit.count < 250) ||
                        !compatibleWithKeyboard(typo, TypedLexicon.key(spelling)))) continue
                val text = if (correctLeft) "$spelling ${surface.substring(typo.length)}"
                    else "${surface.substring(0, anchorLength)} $spelling"
                choices.add(text, ln1p(hit.count.toDouble()) + .35 * ln1p(anchorCount.toDouble()) + ln1p(support))
                if (support >= 2.0) attested.add(text)
                if (support >= 8.0 && literal == null) supported.add(text)
            }
            return true
        }
        for (cut in 1 until raw.length) {
            if (expired()) return null
            val left = raw.substring(0, cut)
            val right = raw.substring(cut)
            val first = dictionary.contextId(left)
            val second = dictionary.contextId(right)
            // Existing two-word readings can only compete with a short, much likelier omission.
            if (first != null && second != null && pairSupport(first, second, last) >= 1.0) return null
            if (first != null && (second == null || right.length == 2) && !consider(right, second, first, false)) return null
            if (second != null && (first == null || left.length == 2) && !consider(left, first, second, true)) return null
        }
        if (expired()) return null
        val winner = choices.winner(0.0, ln(2.5)) ?: return null
        val head = TypedLexicon.key(winner.substringBefore(' '))
        if (head.length >= 4 && winner !in attested && productiveCompoundHead(head, expired)) return null
        return EditedPair(winner, winner in supported)
    }

    private fun compatibleWithKeyboard(typed: String, spelling: String): Boolean {
        // The edit search has already verified an insertion, omission, substitution or swap.
        if (typed.length != spelling.length) return true
        val changed = typed.indices.singleOrNull { typed[it] != spelling[it] } ?: return true
        return dictionary.adjacentKeys(typed[changed], spelling[changed]) == true
    }

    private fun editedTriple(raw: String, expired: () -> Boolean): String? {
        val choices = RussianBoundaryChoices()
        val heads = Array(raw.length) { dictionary.contextId(raw.substring(0, it)) }
        val tails = Array(raw.length) { dictionary.contextId(raw.substring(it)) }
        val prefixEdits = mutableMapOf<String, List<Int>>()
        val following = mutableMapOf<Int, Set<Int>>()
        var remainingVisits = 2_500
        for (left in 1 until raw.length - 1) {
            val first = heads[left]
            for (right in left + 1 until raw.length) {
                if (expired()) return null
                val third = tails[right]
                if (first == null && third == null) continue
                val middle = raw.substring(left, right)
                val second = dictionary.contextId(middle)
                val unknown = when {
                    first != null && second != null && third == null -> 2
                    first != null && second == null && third != null -> 1
                    first == null && second != null && third != null -> 0
                    else -> continue
                }
                val parts = listOf(raw.substring(0, left), middle, raw.substring(right))
                val typo = parts[unknown]
                if (typo.length < 3) continue
                val ids = intArrayOf(first ?: -1, second ?: -1, third ?: -1)
                val alternatives = when (unknown) {
                    2 -> context.following(ids[0], ids[1]).keys + conversation?.following(ids[0], ids[1]).orEmpty().keys
                    1 -> following.getOrPut(ids[0]) {
                        context.following(ids[0]).keys + conversation?.following(ids[0]).orEmpty().keys
                    }
                    else -> {
                        // A known suffix pair is evidence to spend the bounded prefix-search budget.
                        if (context.count(ids[1], ids[2]) == 0 && (conversation?.count(ids[1], ids[2]) ?: 0) == 0) continue
                        prefixEdits.getOrPut(typo) {
                            if (remainingVisits == 0) emptyList() else {
                                val result = search.find(typo, 1, 12, remainingVisits, expired)
                                remainingVisits -= result.visited
                                if (result.complete) result.hits.map { it.id } else emptyList()
                            }
                        }
                    }
                }
                for (word in alternatives) {
                    if (expired()) return null
                    val spelling = dictionary.word(word)
                    if (unknown != 0 && !oneEdit(typo, TypedLexicon.key(spelling))) continue
                    ids[unknown] = word
                    val support = tripleSupport(ids[0], ids[1], ids[2])
                    if (support >= 1.0) {
                        val text = parts.mapIndexed { index, part -> if (index == unknown) spelling else part }
                        choices.add(text.joinToString(" "), ln1p(support))
                    }
                }
            }
        }
        return if (expired()) null else choices.winner(ln1p(8.0), MINIMUM_GAP)
    }

    private fun tripleSupport(first: Int, second: Int, third: Int) = maxOf(
        context.count(first, third, second) / 20.0,
        (conversation?.count(first, third, second) ?: 0).toDouble(),
    )

    private fun considerPair(choices: RussianBoundaryChoices, text: String, first: Int, second: Int, last: Int?, edited: Boolean) {
        val pair = context.count(first, second)
        val support = pairSupport(first, second, last, pair)
        if (support < if (edited) 4.0 else 1.0) return
        val association = 16.0 * pair / context.precedingCount(second).coerceAtLeast(1)
        choices.add(text, ln1p(support) + .35 * ln1p(association) - if (edited) .8 else 0.0)
    }

    private fun pairSupport(first: Int, second: Int, last: Int?, pair: Int = context.count(first, second)): Double {
        val previous = last?.let { context.count(it, second, first) } ?: 0
        val spoken = conversation?.count(first, second) ?: 0
        val spokenPrevious = last?.let { conversation?.count(it, second, first) } ?: 0
        return maxOf(maxOf(pair.toLong(), 4L * previous) / 80.0,
            maxOf(spoken.toLong(), 4L * spokenPrevious) / 4.0)
    }

    companion object {
        private const val MAX_RECOVERY_LENGTH = 18
        private const val MINIMUM_LEGACY_SCORE = 1.577684947652116
        private val MINIMUM_GAP = ln(1.75)

        private fun oneEdit(a: String, b: String): Boolean {
            if (kotlin.math.abs(a.length - b.length) > 1) return false
            val longer = if (a.length >= b.length) a else b
            val shorter = if (a.length >= b.length) b else a
            var i = 0
            while (i < shorter.length && longer[i] == shorter[i]) i++
            if (longer.length != shorter.length) return longer.regionMatches(i + 1, shorter, i, shorter.length - i)
            if (i == shorter.length) return false
            if (longer.regionMatches(i + 1, shorter, i + 1, shorter.length - i - 1)) return true
            return i + 1 < shorter.length && longer[i] == shorter[i + 1] && longer[i + 1] == shorter[i] &&
                longer.regionMatches(i + 2, shorter, i + 2, shorter.length - i - 2)
        }
    }
}
