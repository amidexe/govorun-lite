// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import kotlin.math.hypot
import ru.govorun.keyboard.suggestions.MIN_COMMON_TAP_COUNT
import ru.govorun.swipecore.SwipeCandidate

/** The only differing letter must lie on the segment between its two neighbours.
 * Use actual key bounds, including stagger, and measure distances in key units. */
internal fun passageKey(shorter: String, longer: String, bounds: Map<Char, FloatArray>): Char? {
    if (longer.length != shorter.length + 1) return null
    var i = 0
    while (i < shorter.length && shorter[i] == longer[i]) i++
    if (i == 0 || i == shorter.length || longer[i - 1] == longer[i] ||
        !shorter.regionMatches(i, longer, i + 1, shorter.length - i)) return null
    return longer[i].takeIf { passesThrough(longer[i - 1], it, longer[i + 1], bounds) }
}

internal fun passesThrough(from: Char, via: Char, to: Char, bounds: Map<Char, FloatArray>): Boolean {
    val a = bounds[from] ?: return false
    val b = bounds[via] ?: return false
    val c = bounds[to] ?: return false
    val width = b[2] - b[0]
    val height = b[3] - b[1]
    if (width <= 0f || height <= 0f) return false
    val dx = (c[0] + c[2] - a[0] - a[2]) / (2 * width)
    val dy = (c[1] + c[3] - a[1] - a[3]) / (2 * height)
    val x = (b[0] + b[2] - a[0] - a[2]) / (2 * width)
    val y = (b[1] + b[3] - a[1] - a[3]) / (2 * height)
    val lengthSquared = dx * dx + dy * dy
    val dot = dx * x + dy * y
    if (dot <= 0f || dot >= lengthSquared) return false
    val cross = x * dy - y * dx
    return cross * cross <= .25f * .25f * lengthSquared
}

// The gesture encoder already uses speed and turns. Do not let a language prior
// remove a letter on which the finger paused, or promote a key the stroke missed.
internal fun passageSampled(points: List<TracePoint>, key: FloatArray, removing: Boolean): Boolean {
    var since = Double.NaN
    var visited = false
    var travel = 0.0
    var startX = Double.NaN
    var startY = 0.0
    var lastX = 0.0
    var lastY = 0.0
    val x = (key[0] + key[2]) * .5
    val y = (key[1] + key[3]) * .5
    for (point in points) {
        val dx = (point.x - x) / (key[2] - key[0])
        val dy = (point.y - y) / (key[3] - key[1])
        val distance = dx * dx + dy * dy
        if (distance <= .5 * .5) {
            if (!removing) return true
            visited = true
            if (startX.isNaN()) {
                startX = dx
                startY = dy
                travel = 0.0
            } else {
                // A loop or a reversal within this key adds path length without progress.
                travel += hypot(dx - lastX, dy - lastY)
                if (travel > hypot(dx - startX, dy - startY) + .4) return false
            }
            lastX = dx
            lastY = dy
        } else startX = Double.NaN
        if (distance > .3 * .3) since = Double.NaN
        else if (since.isNaN()) since = point.time
        else if (removing && point.time - since >= 80.0) return false
    }
    return visited
}

internal fun passageWins(gap: Double, firstBoost: Double, secondBoost: Double, margin: Double): Boolean {
    // When both short-context scores approach their ceiling, the decoder has
    // little context contrast left. Otherwise require strong independent evidence.
    val minimum = if (minOf(firstBoost, secondBoost) > 1.5) .1 else 2.0
    return margin.isFinite() && margin > maxOf(minimum, .5 * gap)
}

/** No preceding text: prefer a common two-key reading of a straight stroke
 * only in a near tie. Keep the longer word on a turn, pause or reversal. */
internal fun openingPassage(
    candidates: List<SwipeCandidate>, visible: List<String>,
    points: List<TracePoint>, bounds: Map<Char, FloatArray>, count: (String) -> Int,
): String? {
    val first = candidates.firstOrNull() ?: return null
    if (first.id < 0 || first.word.length != 3 || visible.firstOrNull() != first.word) return null
    for (i in 1 until minOf(3, candidates.size)) {
        val next = candidates[i]
        if (first.score - next.score > .5) break
        if (next.id < 0 || next.word.length != 2 || next.word !in visible) continue
        val key = passageKey(next.word, first.word, bounds) ?: continue
        val longer = count(first.word)
        val shorter = count(next.word)
        if (longer > 0 && shorter >= MIN_COMMON_TAP_COUNT && shorter >= 3L * longer &&
            passageSampled(points, bounds.getValue(key), removing = true)) return next.word
    }
    return null
}

internal fun passageChoice(
    candidates: List<SwipeCandidate>, visible: List<String>, boosts: Map<String, Double>,
    points: List<TracePoint>, bounds: Map<Char, FloatArray>, allowed: (String) -> Boolean,
    compare: (String, String) -> Double,
): String? {
    val leader = candidates.firstOrNull() ?: return null
    if (leader.id < 0 || visible.firstOrNull() != leader.word) return null
    for (index in 1 until minOf(3, candidates.size)) {
        val other = candidates[index]
        val gap = leader.score - other.score
        if (gap > 4.0) break
        if (other.id < 0 || other.word !in visible) continue
        val removing = leader.word.length > other.word.length
        val key = if (removing) passageKey(other.word, leader.word, bounds)
            else passageKey(leader.word, other.word, bounds)
        if (key == null || !passageSampled(points, bounds.getValue(key), removing)) continue
        val firstBoost = boosts[leader.word] ?: 0.0
        val secondBoost = boosts[other.word] ?: 0.0
        if (gap >= 2.0 && firstBoost - secondBoost >= 1.5) return null
        if (!allowed(leader.word) || !allowed(other.word)) return null
        // At most one comparison, and only between words already in the visible list.
        val margin = compare(leader.word, other.word)
        return other.word.takeIf { passageWins(gap, firstBoost, secondBoost, margin) }
    }
    return null
}
