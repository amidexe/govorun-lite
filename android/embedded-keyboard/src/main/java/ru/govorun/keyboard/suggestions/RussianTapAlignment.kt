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
                i > 0 && (raw[i - 1] == letter || i >= 2 && raw[i - 2] == letter) -> 13
                i > 0 && substitution[position + (raw[i - 1] - 'а')] <= 15 -> 19
                i < raw.lastIndex && substitution[position + (raw[i + 1] - 'а')] <= 15 -> 19
                else -> 29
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
}
