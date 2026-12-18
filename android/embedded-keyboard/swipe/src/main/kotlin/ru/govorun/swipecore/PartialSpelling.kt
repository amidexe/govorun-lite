// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

/** Best CTC path, then paths differing at one uncertain frame, in likelihood order. */
object PartialSpelling {
    fun read(scores: FloatArray, alphabet: String, accepts: (String) -> Boolean): String? {
        val blank = alphabet.length
        val stride = blank + 1
        require(blank > 0 && scores.size % stride == 0)
        val frames = scores.size / stride
        val best = IntArray(frames)
        val second = IntArray(frames)
        val gap = FloatArray(frames)
        for (frame in 0 until frames) {
            val offset = frame * stride
            var first = blank
            var runnerUp = -1
            for (letter in alphabet.indices) {
                if (scores[offset + letter] > scores[offset + first]) {
                    runnerUp = first
                    first = letter
                } else if (runnerUp == -1 || scores[offset + letter] > scores[offset + runnerUp]) {
                    runnerUp = letter
                }
            }
            best[frame] = first
            second[frame] = runnerUp
            gap[frame] = scores[offset + first] - scores[offset + runnerUp]
        }
        fun collapse(change: Int) = buildString {
            var previous = blank
            for (i in best.indices) {
                val letter = if (i == change) second[i] else best[i]
                if (letter != blank && letter != previous) append(alphabet[letter])
                previous = letter
            }
        }
        val raw = collapse(-1)
        if (raw.length < 2) return null
        if (accepts(raw)) return raw
        // At most eight alternatives, with the original first letter. Otherwise
        // leave the previous label in place until the trace gives more evidence.
        repeat(minOf(8, frames)) {
            var index = 0
            for (i in 1 until frames) if (gap[i] < gap[index]) index = i
            gap[index] = Float.POSITIVE_INFINITY
            val variant = collapse(index)
            if (variant.length >= 2 && variant.first() == raw.first() && variant != raw &&
                accepts(variant)) return variant
        }
        return null
    }
}
