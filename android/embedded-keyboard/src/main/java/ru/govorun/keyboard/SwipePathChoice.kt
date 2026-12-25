// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

/** A segment can pass through several keys, but a distinct turn must be explained
 * by an actual letter. Leave ambiguous paths and the model's best match alone. */
internal fun swipePathChoice(
    winner: String, alternatives: Sequence<String>, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
): String? {
    if (points.size !in 3..8193 || !winner.all(Char::isLetter)) return null
    val first = points.first()
    val start = bounds.values.singleOrNull { key ->
        first.x >= key[0] && first.x < key[2] && first.y >= key[1] && first.y < key[3]
    } ?: return null
    // A stroke entering the letters from the toolbar or space can start at the outer
    // edge. Only trim the approach while it stays on that same key.
    val offset = if (insideSwipeKey(first, start, .25)) 0 else {
        if (start[1] > 0f && start[3] < 1f) return null
        var i = 1
        while (i < points.size && !insideSwipeKey(points[i], start, .25)) {
            if (!insideSwipeKey(points[i], start, 0.0)) return null
            i++
        }
        if (i >= points.lastIndex) return null
        i
    }
    val stroke = if (offset == 0) points else points.subList(offset, points.size)
    val anchors = swipeAnchorWord(stroke, bounds, preserveReversals = true) ?: return null
    fun accountsForTurns(word: String): Boolean {
        if (word.firstOrNull() != anchors.first() || word.lastOrNull() != anchors.last()) return false
        var index = 0
        for (c in word) if (c == anchors[index] && ++index == anchors.length) return true
        return false
    }
    if (accountsForTurns(winner.lowercase().replace('ё', 'е'))) return null
    for (alternative in alternatives) {
        val letters = alternative.lowercase().replace('ё', 'е')
        if (!accountsForTurns(letters)) continue
        // Additional letters on straight segments must also be visited in order.
        var index = 0
        var previous: TracePoint? = null
        for (point in stroke) {
            // Duplicate delivery of one sample cannot confirm two letters.
            if (point == previous) continue
            previous = point
            val box = bounds[letters[index]] ?: break
            if (insideSwipeKey(point, box, .2) && ++index == letters.length) return alternative
        }
    }
    return null
}
