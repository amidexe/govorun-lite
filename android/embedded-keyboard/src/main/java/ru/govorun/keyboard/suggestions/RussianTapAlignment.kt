// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

/** Costs for a single sequence of touches, shared by candidate search and ranking. */
internal class RussianTapAlignment(
    private val raw: String,
    private val costs: Array<IntArray>,
    private val substitution: IntArray,
) : (String) -> Int {
    private val rows = Array(3) { IntArray(raw.length + 3) }

    fun favors(at: Int, letter: Char): Boolean =
        costs[at][letter - 'а'] < substitution[(raw[at] - 'а') * 32 + (letter - 'а')]

    /** Reuse the measured costs. Each differing letter must be supported by that tap. */
    fun supportsOmissionWithSlips(word: String): Boolean {
        if (word.length != raw.length + 1) return false
        gaps@ for (gap in 1 until word.lastIndex) {
            var slips = 0
            for (i in raw.indices) {
                val letter = word[if (i < gap) i else i + 1]
                if (raw[i] == letter) continue
                if (letter !in 'а'..'я' || !favors(i, letter)) continue@gaps
                slips++
            }
            if (slips >= 2) return true
        }
        return false
    }

    /** A burst inside the word, or two independent repeated keys. Removing two
     * unrelated touches can turn an inflected word into a shorter, frequent form. */
    fun supportsExtraTaps(word: String): Boolean {
        if (word.length < 3 || raw.length != word.length + 2 ||
            raw.first() != word.first() || raw.last() != word.last()) return false
        // A short word joined to an almost intact spelling can explain both edges.
        for (start in 0..2) {
            var changes = 0
            for (i in word.indices) if (raw[start + i] != word[i] && ++changes > 1) break
            if (changes <= 1) return false
        }
        for (a in 1 until raw.lastIndex - 1) {
            gaps@ for (b in a + 1 until raw.lastIndex) {
                if (b != a + 1 && (raw[a] != raw[a - 1] || raw[b] != raw[b - 1])) continue
                var slips = 0
                for (i in word.indices) {
                    val at = when {
                        i < a -> i
                        i < b - 1 -> i + 1
                        else -> i + 2
                    }
                    if (word[i] != raw[at] && (++slips > 1 || costs[at][word[i] - 'а'] > NEIGHBOR)) continue@gaps
                }
                if (slips == 1) return true
            }
        }
        return false
    }

    /** Restricted Damerau distance, in tenths. A tap between neighbors and an accidental repeat cost less. */
    override fun invoke(target: String): Int {
        val length = target.length
        var older = rows[0]
        var last = rows[1]
        var row = rows[2]
        for (j in 0..length) last[j] = 23 * j
        for (i in raw.indices) {
            val letter = raw[i]
            val position = (letter - 'а') * 32
            val extra = when {
                i > 0 && (raw[i - 1] == letter || i >= 2 && raw[i - 2] == letter) -> REPEAT
                i > 0 && substitution[position + (raw[i - 1] - 'а')] <= NEIGHBOR -> 19
                i < raw.lastIndex && substitution[position + (raw[i + 1] - 'а')] <= NEIGHBOR -> 19
                else -> EXTRA
            }
            row[0] = last[0] + extra
            for (j in target.indices) {
                val replace = last[j] + costs[i][target[j] - 'а']
                var value = minOf(replace, last[j + 1] + extra, row[j] + 23)
                if (i > 0 && j > 0 && raw[i - 1] == target[j] && letter == target[j - 1]) {
                    value = minOf(value, older[j - 1] + 12)
                }
                row[j + 1] = value
            }
            val temp = older
            older = last
            last = row
            row = temp
        }
        return last[length]
    }

    companion object {
        const val REPEAT = 13
        private const val NEIGHBOR = 15
        private const val EXTRA = 29
        const val TWO_EXTRA_AND_SLIP = REPEAT + EXTRA + NEIGHBOR
    }
}
