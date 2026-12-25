// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import ru.govorun.keyboard.suggestions.MIN_COMMON_TAP_COUNT
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.swipecore.FutoSwipeEngine
import ru.govorun.swipecore.SwipeContextScorer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln

/** A weak, unpersonalized winner can share the regular language query with
 * one attested continuation that the beam missed. No additional inference. */
internal class UncommonSwipe(
    private val path: SwipeFit,
    private val original: SwipeFit.Match,
    private val options: List<SwipeFit.Match>,
    private val next: SwipeFit.Match?,
) {
    var jointChoice: String? = null
        private set

    fun include(score: SwipeContextScorer): SwipeContextScorer {
        val common = options.maxByOrNull { it.frequency } ?: return score
        if (common.frequency < MIN_COMMON_TAP_COUNT) return score
        return score.considering(common.word) { words, scores ->
            if (words.first() == original.word && prefer(words, scores) == common.word) {
                jointChoice = common.word
            }
        }
    }

    fun choice(score: ((List<String>) -> DoubleArray?)?, allowRunnerUp: Boolean): String? {
        // Frequency alone must never displace a deliberate spelling.
        val fallback = next?.takeIf { allowRunnerUp && it.endpoints < 3.0 && it.interior < 1.5 &&
            it.motion <= original.motion + .1 &&
            it.cost <= original.cost && path.closer(it.word, original.word) }?.word
        if (score == null || options.isEmpty()) return fallback
        val shortlist = linkedSetOf(original.word)
        options.sortedBy { it.cost }.take(2).forEach { shortlist.add(it.word) }
        options.sortedByDescending { it.frequency }.take(2).forEach { shortlist.add(it.word) }
        if (next != null) shortlist.add(next.word)
        val words = shortlist.toList()
        val scores = score(words) ?: return fallback
        if (scores.size != words.size || scores.any { !it.isFinite() }) return fallback
        return prefer(words, scores) ?: fallback
    }

    private fun prefer(words: List<String>, scores: DoubleArray): String? {
        val best = scores.indices.maxBy { scores[it] }
        val candidate = options.firstOrNull { it.word == words[best] } ?: return null
        val margin = scores[best] - scores[0]
        // Without better alignment, language alone cannot justify skipping or
        // inserting key visits. A doubled letter does not need a second visit.
        val decisive = candidate.frequency >= MIN_COMMON_TAP_COUNT &&
            scores[best] >= -ln(100.0) && margin >= ln(1_000_000.0) &&
            candidate.keyVisits == original.keyVisits
        val supported = scores[best] >= -ln(10_000.0) && margin >= ln(100_000.0) &&
            candidate.motion <= original.motion + .1 && path.closer(candidate.word, original.word)
        return candidate.word.takeIf { decisive || supported }
    }
}

internal fun uncommonSwipe(
    engine: FutoSwipeEngine, result: FutoSwipeEngine.Result, visible: List<String>,
    points: List<TracePoint>, bounds: Map<Char, FloatArray>, lexicon: TypedLexicon,
    hasContext: Boolean, allowed: (Int, String) -> Boolean,
): UncommonSwipe? {
    val leader = result.candidates.firstOrNull() ?: return null
    val word = leader.word
    if (word.length !in 4..16 || visible.firstOrNull() != word) return null
    val rival = result.candidates.firstOrNull { it.word == visible.getOrNull(1) }
        ?.takeIf { it.id >= 0 && abs(it.word.length - word.length) <= 2 &&
            leader.score - it.score <= 1.0 && allowed(it.id, it.word) }
    if (rival == null && !hasContext) return null
    val path = SwipeFit.measure(points, bounds) ?: return null
    val original = path.match(word, 1) ?: return null
    fun fit(surface: String) = lexicon.id(surface)?.let { path.match(surface, lexicon.frequency(it)) }
    val next = rival?.let { fit(it.word) }
    val options = ArrayList<SwipeFit.Match>()
    val ending = word.takeLast(2)
    if (hasContext && word.length >= 5) {
        engine.unreviewedContinuations(result, path.starts()) { id, candidate ->
            if (candidate == word || !candidate.endsWith(ending) || abs(candidate.length - word.length) > 2 ||
                !path.plausibleEndpoints(candidate)) return@unreviewedContinuations
            val fit = fit(candidate) ?: return@unreviewedContinuations
            if (fit.interior <= 1.5 && (fit.cost <= original.cost || fit.frequency >= MIN_COMMON_TAP_COUNT) &&
                allowed(id, candidate)) options.add(fit)
        }
    }
    return UncommonSwipe(path, original, options, next)
}

/** Squared distances in key pitches, sampled by arc length. Only the comparison
 * is resampled. The encoder, game recording and touch timestamps are unchanged. */
internal class SwipeFit private constructor(
    private val trace: Curve,
    private val centers: Map<Char, Pair<Double, Double>>,
    private val distances: Map<Char, DoubleArray>,
) {
    data class Match(val word: String, val frequency: Int, val endpoints: Double, val interior: Double, val coverage: Double) {
        val motion = .26 * endpoints + interior + .8 * coverage
        val cost = motion - .09 * ln(1.0 + frequency)
        val keyVisits get() = 1 + (1 until word.length).count { word[it] != word[it - 1] }
    }

    fun closer(candidate: String, original: String): Boolean {
        val alternative = deviation(candidate) ?: return false
        val previous = deviation(original) ?: return false
        return alternative + 1e-6 < previous
    }

    private fun deviation(word: String): Double? {
        val keys = word.map { centers[it] ?: return null }
        val ideal = sample(keys.size, { keys[it].first }, { keys[it].second }) ?: return null
        var sum = 0.0
        for (i in trace.x.indices) {
            val u = trace.x[i] - ideal.x[i]
            val v = trace.y[i] - ideal.y[i]
            sum += u * u + v * v
        }
        return sum / SAMPLES
    }

    // The finger may settle on the first letter just after contact. Only
    // search the opening eighth of the curve and retain the actual down
    // position in the alignment cost and the two-key distance limit.
    private fun early(key: Char) = distances[key]?.let { d ->
        (0..SAMPLES / 8).minOf { d[it] }
    } ?: Double.POSITIVE_INFINITY

    fun starts() = distances.keys.filter { early(it) <= 1.5 }.sortedBy(::early)

    fun endpoints(word: String) = (distances[word.first()]?.first() ?: Double.POSITIVE_INFINITY) +
        (distances[word.last()]?.last() ?: Double.POSITIVE_INFINITY)

    fun plausibleEndpoints(word: String): Boolean {
        val last = distances[word.last()]?.last() ?: return false
        return endpoints(word) < 4.0 && early(word.first()) + last <= 1.5
    }

    fun match(word: String, frequency: Int): Match? {
        if (word.length < 3) return null
        val first = distances[word.first()] ?: return null
        val end = distances[word.last()] ?: return null
        // A cheap monotone alignment. A single contact may cover repeated letters.
        // Conversely a long detour must be close to some key of the candidate.
        val cost = DoubleArray(SAMPLES)
        val nearest = DoubleArray(SAMPLES) { minOf(first[it], end[it]) }
        for (i in 1 until word.lastIndex) {
            val d = distances[word[i]] ?: return null
            var best = Double.POSITIVE_INFINITY
            for (j in cost.indices) {
                best = minOf(best, cost[j])
                cost[j] = best + d[j]
                nearest[j] = minOf(nearest[j], d[j])
            }
        }
        return Match(word, frequency, first.first() + end.last(), cost.min() / (word.length - 2), nearest.average())
    }

    private class Curve(val x: DoubleArray, val y: DoubleArray)

    companion object {
        private const val SAMPLES = 32

        fun measure(points: List<TracePoint>, bounds: Map<Char, FloatArray>): SwipeFit? {
            if (points.size !in 3..8193) return null
            fun FloatArray.x() = (this[0] + this[2]) * .5
            fun FloatArray.y() = (this[1] + this[3]) * .5
            val corner = bounds['й'] ?: return null
            val dx = ((bounds['х'] ?: return null).x() - corner.x()) / 10
            val dy = (bounds['ф'] ?: return null).y() - corner.y()
            if (!dx.isFinite() || !dy.isFinite() || dx <= 0.0 || dy <= 0.0) return null
            val trace = sample(points.size, { points[it].x / dx }, { points[it].y / dy }) ?: return null
            val centers = bounds.mapValues { (_, box) -> box.x() / dx to box.y() / dy }
            return SwipeFit(trace, centers, centers.mapValues { (_, center) ->
                DoubleArray(SAMPLES) { j ->
                    val u = trace.x[j] - center.first
                    val v = trace.y[j] - center.second
                    minOf(4.0, u * u + v * v)
                }
            })
        }

        private inline fun sample(size: Int, xAt: (Int) -> Double, yAt: (Int) -> Double): Curve? {
            val arc = DoubleArray(size)
            for (i in 1 until arc.size) {
                arc[i] = arc[i - 1] + hypot(xAt(i) - xAt(i-1), yAt(i) - yAt(i-1))
            }
            if (!arc.last().isFinite() || arc.last() <= 0.0) return null
            var i = 1
            val x = DoubleArray(SAMPLES)
            val y = DoubleArray(SAMPLES)
            for (j in x.indices) {
                val distance = arc.last() * j / x.lastIndex
                while (i < arc.lastIndex && arc[i] < distance) i++
                val t = (distance - arc[i-1]) / (arc[i] - arc[i-1]).coerceAtLeast(1e-9)
                x[j] = xAt(i-1) + t * (xAt(i) - xAt(i-1))
                y[j] = yAt(i-1) + t * (yAt(i) - yAt(i-1))
            }
            return Curve(x, y)
        }
    }
}
