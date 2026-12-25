// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import ru.govorun.keyboard.suggestions.MIN_COMMON_TAP_COUNT
import ru.govorun.keyboard.suggestions.TypedLexicon
import kotlin.math.hypot
import kotlin.math.ln

private data class NearbyKey(val letter: Char, val x: Double, val y: Double, val cost: Double)

/** Leave reviewed answers in order. Only replace a rejected word if it still leads. */
internal inline fun withoutShortLeader(
    rejected: String, reviewed: List<String>, fallback: Sequence<String>, recover: (List<String>) -> String?,
): List<String> {
    if (rejected !in reviewed) return reviewed
    val kept = (reviewed.asSequence() + fallback).filterNot { it == rejected }.distinct().take(3).toList()
    if (reviewed.first() != rejected) return kept
    val choice = recover(kept) ?: return kept
    return (listOf(choice) + kept.filterNot { it == choice }).take(3)
}

/** Only called after rejecting an unsupported short winner. A plausible
 * dictionary runner-up takes precedence. Otherwise search near the endpoints
 * and, for three letters, the single turn. No second encoder pass. */
internal fun TypedLexicon.shortSwipeAlternative(
    length: Int, runnerUp: String?, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
): String? {
    if (length !in 2..3 || points.size !in 3..8193) return null
    val anchors = swipeAnchors(points, bounds) ?: return null
    if (anchors.size != length) return null
    val box = bounds.values.firstOrNull() ?: return null
    val width = (box[2] - box[0]).toDouble()
    val height = (box[3] - box[1]).toDouble()
    if (width <= 0 || height <= 0) return null
    val dx = (anchors[1].x - anchors[0].x) / width
    val dy = (anchors[1].y - anchors[0].y) / height
    val firstLeg = hypot(dx, dy)
    if (firstLeg <= 0) return null
    val nearby = anchors.mapIndexed { i, point ->
        bounds.mapNotNull { (letter, key) ->
            val x = (key[0] + key[2]) / (2 * width)
            val y = (key[1] + key[3]) / (2 * height)
            val u = x - point.x / width
            val v = y - point.y / height
            // A stroke may start just before its first key. Allow at most one
            // key of approach and retain the other half of the segment.
            val shift = if (i == 0) ((u * dx + v * dy) / firstLeg)
                .coerceIn(0.0, minOf(1.0, firstLeg / 2)) else 0.0
            val a = u - shift * dx / firstLeg
            val b = v - shift * dy / firstLeg
            val cost = a * a + b * b + .25 * shift * shift
            if (cost <= 1.25 * 1.25) NearbyKey(letter, x, y, cost) else null
        }.also { if (it.isEmpty() || it.size > 9) return null }
    }

    val letters = CharArray(length)
    var supported = false
    var best: String? = null
    var score = Double.NEGATIVE_INFINITY
    var second = Double.NEGATIVE_INFINITY
    fun search(i: Int, previous: NearbyKey?, cost: Double) {
        if (i == length) {
            val surface = letters.concatToString()
            if (surface.equals(runnerUp, ignoreCase = true)) {
                supported = true
                return
            }
            val id = id(surface) ?: return
            val count = frequency(id)
            if (count < MIN_COMMON_TAP_COUNT || !predictions.allows(surface) || word(id) != surface) return
            // Same spatial scale in key units as the tap decoder.
            val rank = ln(count.toDouble()) - cost / (2 * .55 * .55)
            if (rank > score) {
                second = score
                score = rank
                best = surface
            } else if (rank > second) second = rank
            return
        }
        for (key in nearby[i]) {
            if (supported) return
            if (previous != null) {
                val x = (anchors[i].x - anchors[i - 1].x) / width
                val y = (anchors[i].y - anchors[i - 1].y) / height
                if ((key.x - previous.x) * x + (key.y - previous.y) * y <= 0) continue
            }
            letters[i] = key.letter
            search(i + 1, key, cost + key.cost)
        }
    }
    search(0, null, 0.0)
    return best?.takeIf { !supported && score - second > ln(2.0) }
}
