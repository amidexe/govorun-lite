// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import ru.govorun.keyboard.suggestions.TypedLexicon
import kotlin.math.hypot

internal data class SwipeOmission(val word: String, val prefer: Boolean)

/** A clipped turn can remove the intended spelling from the beam altogether.
 * Search only inside a rare short winner. Keep both endpoints, reject repeated
 * keys and ambiguous repairs, and consult the existing dictionary in place. */
internal fun TypedLexicon.swipeOmission(
    winner: String, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
): SwipeOmission? {
    if (winner.length !in 3..6 || winner.any { it !in 'а'..'я' }) return null
    val source = id(winner) ?: return null
    val count = frequency(source)
    if (count > 2_000) return null
    val spelling = word(source)
    if (spelling.drop(1).any(Char::isUpperCase)) return null

    var target: String? = null
    var index = 0
    var observations = 0
    val letters = CharArray(winner.length + 1)
    for (i in 1 until winner.length) {
        winner.toCharArray(letters, 0, 0, i)
        winner.toCharArray(letters, i + 1, i)
        for (c in 'а'..'я') {
            if (c == winner[i - 1] || c == winner[i]) continue
            letters[i] = c
            val candidate = id(letters.concatToString()) ?: continue
            val n = frequency(candidate)
            if (n < TypedLexicon.MIN_TWO_EDIT_COUNT) continue
            val form = word(candidate)
            if (!form.all(Char::isLowerCase) || !predictions.allows(form)) continue
            if (target != null) return null
            target = form
            index = i
            observations = n
        }
    }
    val common = target ?: return null
    if (observations < 100 * (count + 1)) return null
    // A name hundreds of times rarer is still a valid literal. Without a
    // measured turn, only a three-order gap over a proper name can win.
    val rareName = spelling.first().isUpperCase() && observations >= 1_000 * (count + 1)
    return SwipeOmission(common, rareName || approachesMissingKey(common, index, points, bounds))
}

/** A straight pass through a key isn't a turn. Require at least half a key's
 * additional approach compared to the direct segment between its neighbours. */
internal fun approachesMissingKey(
    word: String, index: Int, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
): Boolean {
    if (points.size !in 3..8193) return false
    val box = bounds[word[index]] ?: return false
    val width = (box[2] - box[0]).toDouble()
    val height = (box[3] - box[1]).toDouble()
    if (width <= 0 || height <= 0) return false
    val x = (box[0] + box[2]) / 2.0
    val y = (box[1] + box[3]) / 2.0
    var from = 0
    var to = points.lastIndex
    for (i in 0 until index) {
        val key = bounds[word[i]] ?: return false
        while (from < to && !insideSwipeKey(points[from], key, .1)) from++
        if (from >= to) return false
        if (i < index - 1) from++
    }
    for (i in word.lastIndex downTo index + 1) {
        val key = bounds[word[i]] ?: return false
        while (to > from && !insideSwipeKey(points[to], key, .1)) to--
        if (to <= from + 1) return false
        if (i > index + 1) to--
    }
    val px = (x - points[from].x) / width
    val py = (y - points[from].y) / height
    val dx = (points[to].x - points[from].x) / width
    val dy = (points[to].y - points[from].y) / height
    val length = dx * dx + dy * dy
    val fraction = if (length == 0.0) 0.0 else ((px * dx + py * dy) / length).coerceIn(0.0, 1.0)
    val direct = hypot(px - fraction * dx, py - fraction * dy)
    if (direct <= .5) return false
    return (from + 1 until to).any {
        hypot((points[it].x - x) / width, (points[it].y - y) / height) <= direct - .5
    }
}
