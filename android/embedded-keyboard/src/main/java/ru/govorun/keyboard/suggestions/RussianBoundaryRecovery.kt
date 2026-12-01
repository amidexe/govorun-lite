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
) {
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
        val legacy = Choices()
        val alternatives = Choices()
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
        val choices = Choices()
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
        return choices.winner(0.0, MINIMUM_GAP) ?: choices.nearbyWinner(raw, taps) ?:
            if (recoverTriples) editedTriple(raw, expired) else null
    }

    private fun editedTriple(raw: String, expired: () -> Boolean): String? {
        val choices = Choices()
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

    private fun considerPair(choices: Choices, text: String, first: Int, second: Int, last: Int?, edited: Boolean) {
        val pair = context.count(first, second)
        val previous = last?.let { context.count(it, second, first) } ?: 0
        val spoken = conversation?.count(first, second) ?: 0
        val spokenPrevious = last?.let { conversation?.count(it, second, first) } ?: 0
        val support = maxOf(maxOf(pair.toLong(), 4L * previous) / 80.0,
            maxOf(spoken.toLong(), 4L * spokenPrevious) / 4.0)
        if (support < if (edited) 4.0 else 1.0) return
        val association = 16.0 * pair / context.precedingCount(second).coerceAtLeast(1)
        choices.add(text, ln1p(support) + .35 * ln1p(association) - if (edited) .8 else 0.0)
    }

    private class Choices {
        private val scores = mutableMapOf<String, Double>()
        fun add(text: String, score: Double) {
            if (score > (scores[text] ?: Double.NEGATIVE_INFINITY)) scores[text] = score
        }
        /** Resolve a close language-model comparison using an actual neighbor of the measured key. */
        fun nearbyWinner(raw: String, taps: List<List<TypedLexicon.TapOption>>): String? {
            if (taps.size != raw.length || scores.size < 2) return null
            val best = scores.values.maxOrNull() ?: return null
            val nearby = Choices()
            for ((text, score) in scores) {
                val word = TypedLexicon.key(text.replace(" ", ""))
                if (word.length != raw.length) continue
                val j = word.indices.firstOrNull { word[it] != raw[it] } ?: continue
                if (raw.regionMatches(j + 1, word, j + 1, raw.lastIndex - j) &&
                    taps[j].any { it.letter.lowercaseChar() == raw[j] } &&
                    taps[j].any { it.letter.lowercaseChar() == word[j] }) nearby.add(text, score)
            }
            return nearby.winner(maxOf(0.0, best - MINIMUM_GAP), MINIMUM_GAP)
        }

        fun winner(minimum: Double, gap: Double): String? {
            val best = scores.maxByOrNull { it.value } ?: return null
            val runnerUp = scores.asSequence().filter { it.key != best.key }.maxOfOrNull { it.value }
                ?: Double.NEGATIVE_INFINITY
            return best.key.takeIf { best.value >= minimum && best.value - runnerUp >= gap }
        }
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
