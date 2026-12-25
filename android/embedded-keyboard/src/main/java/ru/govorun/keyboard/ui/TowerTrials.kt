// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

internal const val MAX_TRIALS = 32
internal const val SWIPE_GRACE_MS = 4000

/** A public task can take several attempts. Only relative times and numeric
 * outcomes leave the game. The first valid path stays in TrainingAttempt.points
 * so existing one-gesture comparisons keep the same denominator. */
data class TrainingTrial(
    val number: Int, val mode: TrainingMode, val verdict: Int, val rank: Int,
    val rawCount: Int, val startMs: Int, val durationMs: Int,
    val extra: List<TrainingPoint> = emptyList(),
) {
    companion object {
        const val MATCHED = 1
        const val ASSISTED = 2
        const val MISSED = 3
        const val EMPTY = 4
        const val INVALID = 5
        const val TIMING = 6
        const val PARTIAL = 7
        const val CANCELLED = 8
        const val OVERFLOW = 9
    }
}

internal data class TowerPacket(val first: List<TrainingPoint>, val trials: List<TrainingTrial>, val trace: String? = null)

internal class TowerTrials(
    private val window: Int,
    private val precise: Boolean = false,
    private val resumed: TrainingAttempt? = null,
) {
    private data class Draw(val trial: TrainingTrial, val sample: GameSample?)
    private val draws = ArrayList<Draw>()
    private var sequence = resumed?.trials?.size ?: 0
    private var events = (resumed?.trace?.length ?: 0) / ENCODED_POINT_SIZE
    init {
        if (resumed != null) {
            require(precise && resumed.trace != null && window == resumed.windowMs)
            require(resumed.trials.isNotEmpty() && resumed.trials.none { it.verdict <= TrainingTrial.ASSISTED })
        }
    }
    val count get() = (resumed?.trials?.size ?: 0) + draws.size
    val hasAttempts get() = count > 0
    // Reserve room for an unfinished group of taps AND the next whole swipe.
    // End the task before accepting input that could not be recorded.
    val atCapacity get() = precise && (count >= MAX_TRIALS - 1 ||
        events > MAX_PACKET_POINTS - MAX_RECORDING_POINTS - 15)

    fun add(mode: TrainingMode, verdict: Int, rank: Int, rawCount: Int, start: Int,
            duration: Int, sample: GameSample? = null) {
        if (precise) {
            check(count < MAX_TRIALS && rawCount in 0..MAX_RECORDING_POINTS)
            check((sample != null) == (verdict in TrainingTrial.MATCHED..TrainingTrial.EMPTY))
            if (sample != null) {
                check(sample.mode == mode && sample.trace?.length == rawCount * ENCODED_POINT_SIZE)
                events += rawCount
                check(events <= MAX_PACKET_POINTS)
            }
        }
        val count = if (precise) rawCount else rawCount.coerceIn(0, MAX_WORD_SWIPE_POINTS)
        val trial = TrainingTrial(++sequence, mode, verdict, rank, count,
            start.coerceIn(0, window), duration.coerceIn(0, 30000))
        // Bound both the in-memory history and the queue. In an unusually
        // long series always retain the first valid draw and the final one.
        if (draws.size == MAX_TRIALS) {
            val first = draws.indexOfFirst { it.sample != null }
            draws.removeAt(if (first == 1) 2 else 1)
        }
        draws.add(Draw(trial, sample))
    }

    /** Keep every complete tap sequence. Split the remaining budget between
     * swipes by duration, giving short gestures their own time resolution. */
    fun packet(): TowerPacket {
        if (precise) {
            val stream = buildString(events * ENCODED_POINT_SIZE) {
                resumed?.trace?.let { append(it) }
                for (draw in draws) draw.sample?.trace?.let { append(it) }
            }
            check(stream.length == events * ENCODED_POINT_SIZE)
            return TowerPacket(emptyList(), resumed?.trials.orEmpty() + draws.map { it.trial }, stream)
        }
        if (draws.isEmpty()) return TowerPacket(emptyList(), emptyList())
        if (draws.size == 1) {
            val one = draws.first()
            return TowerPacket(one.sample?.uploadPoints().orEmpty(), listOf(one.trial))
        }
        val budget = IntArray(draws.size) { i ->
            val s = draws[i].sample
            when (s?.mode) {
                null -> 0
                TrainingMode.SWIPE -> minOf(4, s.points.size)
                else -> s.points.size
            }
        }
        var spare = MAX_UPLOAD_POINTS - budget.sum()
        while (spare > 0) {
            var next = -1
            var largest = 0.0
            for (i in draws.indices) {
                val s = draws[i].sample ?: continue
                if (budget[i] == s.points.size) continue
                val interval = s.points.last().ms.toDouble() / (budget[i] - 1)
                if (interval > largest) {
                    largest = interval
                    next = i
                }
            }
            if (next < 0) break
            budget[next]++
            spare--
        }
        var first: List<TrainingPoint>? = null
        val trials = draws.mapIndexed { i, draw ->
            val points = draw.sample?.uploadPoints(budget[i]) ?: return@mapIndexed draw.trial
            if (first == null) {
                first = points
                draw.trial
            } else draw.trial.copy(extra = points)
        }
        return TowerPacket(first.orEmpty(), trials)
    }
}
