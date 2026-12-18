// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

/** Weigh the word ending and the letter under an ambiguous touch against other continuations. */
internal class WordBoundaryLexicon(private val lexicon: TypedLexicon) {
    // A cumulative weight every 32 ids keeps even a two-letter prefix cheap on touch-down.
    private val weights = LongArray((lexicon.size + 31) / 32 + 1)

    init {
        for (id in 0 until lexicon.size) weights[id / 32 + 1] += lexicon.frequency(id).toLong()
        for (i in 1 until weights.size) weights[i] += weights[i - 1]
    }

    private fun before(id: Int): Long {
        var sum = weights[id / 32]
        for (i in id / 32 * 32 until id) sum += lexicon.frequency(i)
        return sum
    }

    private fun weight(ids: IntRange): Long =
        if (ids.isEmpty()) 0 else before(ids.last + 1) - before(ids.first)

    private fun endingWeight(ids: IntRange, length: Int): Long {
        var end = ids.first
        while (end <= ids.last && lexicon.characterCount(end) == length) end++
        return weight(ids.first until end)
    }

    /** Signed displacement of the English letter/Space seam in units of its touch band. */
    fun englishSpaceBias(prefix: String, letter: Char): Float {
        if (prefix.length !in 2..32) return 0f
        val ids = lexicon.prefixIds(prefix)
        val total = weight(ids)
        if (total == 0L) return 0f
        val ending = endingWeight(ids, prefix.length)
        if (ending * 2 > total) return -1f
        val continuation = weight(lexicon.prefixIds(prefix + letter))
        if (continuation * 2 > total) return 1f
        if (continuation * 20 > total) return .2f
        if (prefix.length < 3) return 0f
        if (ending * 20 >= total && continuation * 100 < ending) return -1f

        // Space can also confirm a nearly finished word. A spelling with a majority
        // of the frequency mass must contain the weighted median entry.
        val middle = before(ids.first) + total / 2
        var low = ids.first
        var high = ids.last
        while (low < high) {
            val mid = (low + high) ushr 1
            if (before(mid + 1) <= middle) low = mid + 1 else high = mid
        }
        if (lexicon.characterCount(low) == prefix.length + 1) {
            val word = lexicon.word(low).lowercase()
            if (endingWeight(lexicon.prefixIds(word), word.length) * 5 >= total * 4) return -1f
        }
        return 0f
    }

    /** A space or the touched letter when supported by the lexicon, null for a geometric hit. */
    fun preferredKey(prefix: String, letter: Char): Char? {
        if (prefix.length !in 2..32) return null
        val ids = lexicon.prefixIds(prefix)
        val total = weight(ids)
        if (total == 0L) return null
        val ending = endingWeight(ids, prefix.length)
        if (ending * 2 > total) return ' '
        val next = lexicon.prefixIds(prefix + letter)
        val continuation = weight(next)
        if (continuation > ending && continuation * 2 > total) return letter
        // At a shared stem, several different letters can be plausible. Compare the
        // two complete spellings on this boundary, ignoring low-support branches.
        if (letter in 'а'..'я' && continuation * 20 > total &&
            endingWeight(next, prefix.length + 1) > ending * 20) return letter
        // A known English prefix whose usual continuations are elsewhere supports Space in the seam.
        if (letter in 'a'..'z' && prefix.length >= 3 && continuation * 100 < total) return ' '
        // A unique, one-letter completion can also explain an early tap on Space.
        if (prefix.length >= 4 && ids.first == ids.last &&
            lexicon.characterCount(ids.first) == prefix.length + 1 && continuation == 0L) return ' '
        return null
    }
}
