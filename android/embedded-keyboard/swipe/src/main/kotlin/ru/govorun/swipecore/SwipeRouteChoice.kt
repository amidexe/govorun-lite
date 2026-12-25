// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

/** Resolve candidates from the native path search. No editor or dictionary lookups here. */
internal object SwipeRouteChoice {
    const val WIDTH = 8

    /** Side suggestions share the exact same shortlist, scores and prefix as the decision. */
    class Reviewed(
        private val data: DoubleArray,
        private val short: IntArray,
        private val lift: DoubleArray,
        private val prior: DoubleArray,
        private val estimates: DoubleArray?,
    ) {
        fun third(visible: List<String>, word: (Int) -> String, allowed: (Int, String) -> Boolean): String? {
            if (visible.size !in 2..3) return null
            var leader = Double.NaN
            var best = Double.NEGATIVE_INFINITY
            var option: String? = null
            for (j in short.indices) {
                val i = short[j]
                val p = i * WIDTH
                val id = data[p].toInt()
                val surface = word(id)
                val score = motionScore(data, i, lift, prior, estimates != null) +
                    (estimates?.get(j)?.coerceIn(-30.0, 0.0) ?: 0.0)
                if (surface == visible[0]) {
                    leader = score
                    continue
                }
                if (surface == visible[1] || data[p + 1] !in 3.0..16.0 ||
                    data[p + 4] >= 1.6 || data[p + 7] >= 2.5) continue
                val current = surface == visible.getOrNull(2)
                // Keep the existing suggestion in a close call. The other
                // two slots are never displaced by a less certain route.
                val rank = if (current) score + 1.0 else score
                if (rank < best || rank == best && !current) continue
                if (!current && !allowed(id, surface)) continue
                best = rank
                option = surface
            }
            return option?.takeIf { it != visible.getOrNull(2) && best >= leader - 6.0 }
        }
    }

    inline fun choose(
        data: DoubleArray, hasHistory: Boolean, lift: DoubleArray, prior: DoubleArray,
        retain: (Reviewed) -> Unit = {},
        noinline expand: ((IntArray, DoubleArray) -> SwipeReview.Response?)? = null,
        opening: (IntArray, Int) -> Int = { _, selected -> selected },
        query: (IntArray) -> DoubleArray?,
    ): Int {
        val width = WIDTH
        val count = data.size / width
        val limit = minOf(count, 6)
        val short = IntArray(limit)
        val rough = DoubleArray(count)
        for (i in 0 until count) {
            val p = i * width
            rough[i] = data[p + 3] + 0.5 * data[p + 2] + prior[i] + lift[i] -
                4 * data[p + 4] - data[p + 5] - data[p + 6]
            // Keep the other candidates ordered by motion and the inexpensive context model.
            if (i == 0) continue
            var pos = minOf(i, limit)
            while (pos > 1 && rough[i] > rough[short[pos - 1]]) {
                if (pos < limit) short[pos] = short[pos - 1]
                pos--
            }
            if (pos < limit) short[pos] = i
        }
        val challenger = short[1]
        val offset = challenger * width
        val precise = data[4] < PRECISE_PATH
        if (!hasHistory) {
            if (precise) return -1
            retain(Reviewed(data, short, lift, prior, null))
            val next = if (limit > 2) maxOf(rough[0], rough[short[2]]) else rough[0]
            if (data[offset + 1] !in 3.0..16.0) return -1
            val gap = rough[challenger] - next
            val fit = data[offset + 4]
            val peak = data[offset + 7]
            val closer = gap >= 1.5 && peak < 1.6 && fit < 1.4 && data[4] - fit >= 0.1
            // A small difference in fit is inconclusive on rounded strokes.
            // Require a good absolute fit, no large missed turn and a clear lead.
            val close = gap >= 1.0 && peak < 1.2 && fit < 0.9 && fit - data[4] <= 0.1 &&
                data[offset + 2] >= data[2]
            val original = if (closer || close) data[offset].toInt()
                else compareRoutes(data, short, lift, prior, null)
            return opening(short, original)
        }
        val lead = rough[0] - rough[challenger]
        val usual = !precise && (lead < 1.5 || lead < 3.0 && data[offset + 4] - data[4] < 0.1 &&
            data[offset + 4] < 1.0 && data[offset + 7] < 1.5)
        if (!usual && !needsContext(data, short, lift, prior)) return -1
        val estimates: DoubleArray
        val hints: DoubleArray?
        if (expand == null) {
            estimates = query(short) ?: return -1
            hints = null
        } else {
            val pool = candidates(data, short, rough)
            val priority = DoubleArray(pool.size) { initialScore(data, pool[it], rough) }
            val reviewed = expand(pool, priority) ?: return -1
            if (reviewed.order.size != limit) return -1
            for (j in short.indices) short[j] = pool[reviewed.order[j]]
            estimates = reviewed.scores
            hints = reviewed.hints
        }
        if (estimates.size != limit || estimates.any { !it.isFinite() }) return -1
        retain(Reviewed(data, short, lift, prior, estimates))
        var selected = -1
        if (usual) {
            if (lead < 1.5) {
                selected = contextualChoice(data, short, rough, lift, prior, estimates, singlePrior = false)
            }
            if (selected < 0) {
                selected = contextualChoice(data, short, rough, lift, prior, estimates, singlePrior = true)
            }
        }
        if (selected < 0) selected = compareRoutes(data, short, lift, prior, estimates)
        return if (hints == null) selected else
            confirm(data, short, lift, prior, estimates, hints, selected)
    }

    internal fun initialScore(data: DoubleArray, i: Int, rough: DoubleArray): Double =
        rough[i] - 0.5 * data[i * WIDTH + 1] - 2 * minOf(data[i * WIDTH + 4], 0.75)

    /** Consider up to 12 starts alongside the original six. Only the six
     * surviving words need all their tokens scored by the language model. */
    internal fun candidates(data: DoubleArray, short: IntArray, rough: DoubleArray): IntArray {
        if (short.size == rough.size) return short
        val top = IntArray(minOf(12, rough.size))
        for (i in rough.indices) {
            val score = initialScore(data, i, rough)
            var slot = minOf(i, top.size)
            while (slot > 0 && score > initialScore(data, top[slot - 1], rough)) {
                if (slot < top.size) top[slot] = top[slot - 1]
                slot--
            }
            if (slot < top.size) top[slot] = i
        }
        val count = top.count { it !in short }
        val pool = short.copyOf(short.size + count)
        var at = short.size
        for (i in top) if (i !in short) pool[at++] = i
        return pool
    }

    /** Test for agreement between a contextual opening and the whole word.
     * Discount the lift already supplied by the fast word model. */
    internal fun confirm(
        data: DoubleArray, short: IntArray, lift: DoubleArray, prior: DoubleArray,
        estimates: DoubleArray, hints: DoubleArray, selected: Int,
    ): Int {
        val current = short.indexOfFirst { data[it * WIDTH].toInt() == selected }.coerceAtLeast(0)
        val base = short[current] * WIDTH
        val currentFit = data[base + 4]
        fun evidence(j: Int) = hints[j].coerceIn(-6.0, 6.0) - lift[short[j]]
        val initial = evidence(current)
        // If both readings follow the keys, a stronger opening alone cannot
        // discard a suffix or override the better path. Require a clear lead
        // for the whole word, or positive evidence and a closer, uncut trace.
        fun aligned(j: Int): Boolean {
            val p = short[j] * WIDTH
            if (data[p + 4] >= PRECISE_PATH || data[p + 4] > currentFit + 0.1 ||
                data[p + 7] >= 1.0 || data[p + 5] >= 0.5 || data[p + 6] >= 0.5) return false
            val start = evidence(j)
            val word = estimates[j] - estimates[current]
            val closer = data[p + 4] < currentFit && data[p + 1] >= data[base + 1]
            return start - initial >= 2.0 && word + start - initial >= 1.0 &&
                (word >= 1.0 || closer && start >= 1.0)
        }
        var winner = 0
        var best = Double.NEGATIVE_INFINITY
        var next = best
        for (j in short.indices) {
            val i = short[j]
            val bonus = if (aligned(j)) 0.25 * (evidence(j) - initial) else 0.0
            val score = motionScore(data, i, lift, prior, true) +
                estimates[j].coerceIn(-30.0, 0.0) + evidence(j) + bonus
            if (score > best) {
                next = best
                best = score
                winner = j
            } else if (score > next) next = score
        }
        if (winner == 0 || winner == current || best - next < 1.0) return selected
        val id = short[winner]
        val p = id * WIDTH
        if (data[p + 1] !in 3.0..16.0 || data[p + 4] >= 1.6 || data[p + 4] - data[4] >= 0.65 ||
            data[p + 7] >= 2.5 || data[p + 7] >= 1.6 && estimates[winner] - estimates[0] < 2.0) return selected
        val closeReading = aligned(winner)
        if (estimates[winner] < -30.0 || evidence(winner) < initial ||
            !closeReading && estimates[winner] < estimates[current]) return selected
        val motion = motionScore(data, id, lift, prior, true)
        val currentMotion = motionScore(data, short[current], lift, prior, true)
        if (motion < currentMotion - 10.0) return selected
        if (!closeReading && currentFit <= CLOSE_PATH && data[p + 4] > currentFit &&
            motion + estimates[winner].coerceIn(-30.0, 0.0) <
            currentMotion + estimates[current].coerceIn(-30.0, 0.0)) return selected
        return data[p].toInt()
    }

    // Same threshold as review_pool. A precise route only competes with the
    // original beam, and a close alternative needs a larger language margin.
    const val PRECISE_PATH = 0.24
    private const val CLOSE_PATH = 0.4

    private fun distinctPath(data: DoubleArray, p: Int): Boolean =
        data[p + 1] != data[1] || kotlin.math.abs(data[p + 5] - data[5]) > 0.05 ||
            kotlin.math.abs(data[p + 6] - data[6]) > 0.05 ||
            kotlin.math.abs(data[p + 4] - data[4]) > 0.05

    private fun motionScore(data: DoubleArray, i: Int, lift: DoubleArray, prior: DoubleArray,
                            context: Boolean): Double {
        val p = i * WIDTH
        val fit = data[p + 4]
        // The beam already rewards longer words and includes half the log
        // frequency. Remove the latter when the full language score is used.
        // Endpoint errors are already included in the alignment cost.
        val frequency = if (context) -0.5 else 0.5
        val path = 4 * (fit + minOf(fit, 0.75))
        return data[p + 3] - 0.5 * data[p + 1] + frequency * data[p + 2] -
            path + prior[i] + 0.5 * lift[i]
    }

    /** Extra evidence for the first word only. Keep the original result
     * when the gesture is ambiguous, unsupported or a poor match. */
    inline fun openingChoice(
        data: DoubleArray, short: IntArray, lift: DoubleArray, prior: DoubleArray,
        selected: Int, extra: (Int) -> Double,
    ): Int {
        var current = 0
        var winner = 0
        var best = Double.NEGATIVE_INFINITY
        var next = best
        for (i in short) {
            val p = i * WIDTH
            val id = data[p].toInt()
            if (id == selected) current = i
            // The new measure already accounts for the drawn bends. Reduce
            // the overlapping near-fit, length and frequency bonuses.
            val score = motionScore(data, i, lift, prior, false) +
                2 * minOf(data[p + 4], .75) - .25 * data[p + 1] - .125 * data[p + 2] + extra(id)
            if (!score.isFinite()) return selected
            if (score > best) {
                next = best
                best = score
                winner = i
            } else if (score > next) next = score
        }
        if (winner == current || best - next < .8) return selected
        val w = winner * WIDTH
        val old = current * WIDTH
        if (data[w + 1] !in 3.0..16.0 || data[w + 1] < data[old + 1] - 1 ||
            data[w + 4] >= 1.4 || data[w + 7] >= 1.8 || data[w + 4] - data[old + 4] > .35) return selected
        // Do not trade both a better release point and a closer pass at
        // the worst missed letter for a smoother-looking path.
        if (data[w + 6] > data[old + 6] && data[w + 7] > data[old + 7]) return selected
        val originalMotion = motionScore(data, current, lift, prior, false)
        if (motionScore(data, winner, lift, prior, false) < originalMotion - 2) return selected
        return if (winner == 0) -1 else data[w].toInt()
    }

    internal fun needsContext(data: DoubleArray, short: IntArray, lift: DoubleArray,
                              prior: DoubleArray): Boolean {
        val base = motionScore(data, 0, lift, prior, true)
        for (j in 1 until short.size) {
            val i = short[j]
            val p = i * WIDTH
            val delta = data[p + 4] - data[4]
            if (delta >= 0.65 || data[p + 4] >= 1.6 || data[p + 7] >= 2.5) continue
            val supported = prior[i] - prior[0] + 0.5 * (lift[i] - lift[0]) >= 0.5
            if (!supported && (!distinctPath(data, p) || delta >= 0.25)) continue
            if (motionScore(data, i, lift, prior, true) > base - 3.0) return true
        }
        return false
    }

    internal fun compareRoutes(data: DoubleArray, short: IntArray, lift: DoubleArray,
                               prior: DoubleArray, estimates: DoubleArray?): Int {
        var best = Double.NEGATIVE_INFINITY
        var next = best
        var winner = 0
        for (j in short.indices) {
            val score = motionScore(data, short[j], lift, prior, estimates != null) +
                (estimates?.get(j)?.coerceIn(-30.0, 0.0) ?: 0.0)
            if (score > best) {
                next = best
                best = score
                winner = j
            } else if (score > next) next = score
        }
        if (winner == 0) return -1
        val gap = best - next
        val p = short[winner] * WIDTH
        val fit = data[p + 4]
        val delta = fit - data[4]
        val peak = data[p + 7]
        if (data[p + 1] !in 3.0..16.0 || fit >= 1.6 || peak >= 2.5 || delta >= 0.65) return -1
        val different = distinctPath(data, p)
        if (estimates == null) {
            return if (different && gap >= 0.8 && fit < 1.4 && peak < 1.8 && delta < 0.35)
                data[p].toInt() else -1
        }
        if (gap < (if (data[4] < PRECISE_PATH) 2.0 else 0.6)) return -1
        val evidence = estimates[winner].coerceIn(-30.0, 0.0) - estimates[0].coerceIn(-30.0, 0.0)
        if (peak >= 1.6 && evidence < 2.0) return -1
        val language = evidence > 1.0 || different && evidence > 0.0
        val path = different && delta < -0.1 && evidence > -2.0 && fit < 1.0
        return if (language || path) data[p].toInt() else -1
    }

    internal fun contextualChoice(
        data: DoubleArray, short: IntArray, rough: DoubleArray, lift: DoubleArray,
        prior: DoubleArray, estimates: DoubleArray, singlePrior: Boolean,
    ): Int {
        val width = WIDTH
        val frequency = if (singlePrior) 0.5 else 0.25
        val languageWeight = if (singlePrior) 0.85 else 1.0
        var best = Double.NEGATIVE_INFINITY
        var runnerUp = best
        var winner = 0
        for (j in short.indices) {
            val i = short[j]
            val score = rough[i] - frequency * data[i * width + 2] - 0.5 * lift[i] +
                languageWeight * estimates[j].coerceIn(-30.0, 0.0)
            if (score > best) {
                runnerUp = best
                best = score
                winner = j
            } else if (score > runnerUp) runnerUp = score
        }
        val gap = best - runnerUp
        if (winner == 0 || gap < (if (singlePrior) 0.5 else 1.0)) return -1
        val i = short[winner]
        val p = i * width
        val peak = data[p + 7]
        val fit = data[p + 4]
        if (data[p + 1] !in 3.0..16.0 || peak >= 2.0 || fit >= 1.6) return -1
        val language = estimates[winner].coerceIn(-30.0, 0.0) - estimates[0].coerceIn(-30.0, 0.0)
        val gain = rough[i] - rough[0]
        val delta = fit - data[4]
        if (singlePrior) {
            // A smaller margin is useful only when both the stroke and the
            // language estimate support the alternative independently.
            val close = language > 1.0 && delta < 0.15 && fit < 1.0 && peak < 1.6
            val clear = gap >= 2.0 && language >= 3.0 && delta < 0.65
            return if (close || clear) data[p].toInt() else -1
        }
        // A likely continuation alone must not replace a precisely traced word.
        val closer = gain >= 0 && delta <= -0.10 && gap > 2
        if (language < 2 && !closer) return -1
        val strongPair = prior[i] >= 1.0
        val plausible = data[4] > CLOSE_PATH || delta < 0.10 || (delta <= 0.30 && language > 2 && gain >= 0)
        val smooth = delta < 0.15 || gain >= -0.25 || strongPair
        val supported = gain >= -2 || delta <= 0.05 || (strongPair && delta <= 0.18)
        val agreement = (lift[i] - lift[0] >= 1 || strongPair) && language >= 3 &&
            gain >= 0 && delta <= 0.50 && peak < 1.5
        return if ((plausible && smooth && supported) || agreement) data[p].toInt() else -1
    }
}
