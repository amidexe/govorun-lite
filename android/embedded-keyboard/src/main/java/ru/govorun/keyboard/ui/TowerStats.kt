// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import kotlin.math.roundToInt

/** Local game metrics. No text, coordinates, identifiers or wall clock times. */
internal data class TowerPace(
    val attempts: Int = 0,
    val solved: Int = 0,
    val firstTry: Int = 0,
    val letters: Int = 0,
    val activeMs: Long = 0,
) {
    val wordsPerMinute get() = rate(solved)
    val lettersPerMinute get() = rate(letters)
    val accuracy get() = if (attempts == 0) null else (firstTry * 100.0 / attempts).roundToInt()
    private fun rate(n: Int) = if (activeMs == 0L) null else (n * 60000.0 / activeMs).roundToInt()

    operator fun plus(other: TowerPace) = TowerPace(
        attempts + other.attempts, solved + other.solved, firstTry + other.firstTry,
        letters + other.letters, activeMs + other.activeMs,
    )

    fun valid() = attempts in 0..Int.MAX_VALUE / 15 && solved in 0..attempts &&
        firstTry in 0..solved && letters in solved * 3..solved * 15 && activeMs in 0L..attempts * 30000L
}

/** One observation per finished prompt. The clock includes reading and retries.
 * A change of method credits the final method, never both. The first swipe is
 * scored separately against the decoder, even when the game awards assistance. */
internal data class TowerStats(
    val taps: TowerPace = TowerPace(),
    val swipes: TowerPace = TowerPace(),
    val untouched: Int = 0,
    val untouchedMs: Long = 0,
    val streak: Int = 0,
    val longest: Int = 0,
    val fastestMs: Int = 0,
    val gestures: Int = 0,
    val topOne: Int = 0,
    val topThree: Int = 0,
    // A floor can be earned with any of the three suggestions. Only the
    // first choice on an unedited first attempt would work in an editor.
    val cleanSwipes: Int? = 0,
) {
    val total get() = taps + swipes + TowerPace(attempts = untouched, activeMs = untouchedMs)
    val cleanWords get() = cleanSwipes?.let { taps.firstTry + it }

    fun record(method: TrainingMode, result: Int, length: Int, elapsedMs: Int, swipeRank: Int?): TowerStats {
        val solved = result == TrainingAttempt.SOLVED || result == TrainingAttempt.CORRECTED
        val clean = result == TrainingAttempt.SOLVED
        val time = elapsedMs.coerceIn(0, 30000)
        val word = TowerPace(1, if (solved) 1 else 0, if (clean) 1 else 0, if (solved) length else 0, time.toLong())
        val chain = if (clean) streak + 1 else 0
        return copy(
            taps = if (method == TrainingMode.TAP || method == TrainingMode.OVERLAP) taps + word else taps,
            swipes = if (method == TrainingMode.SWIPE) swipes + word else swipes,
            untouched = untouched + if (method == TrainingMode.SKIP) 1 else 0,
            untouchedMs = untouchedMs + if (method == TrainingMode.SKIP) time else 0,
            streak = chain,
            longest = maxOf(longest, chain),
            fastestMs = if (solved && time > 0 && (fastestMs == 0 || time < fastestMs)) time else fastestMs,
            gestures = gestures + if (swipeRank != null) 1 else 0,
            topOne = topOne + if (swipeRank == 1) 1 else 0,
            topThree = topThree + if (swipeRank != null && swipeRank in 1..3) 1 else 0,
            cleanSwipes = cleanSwipes?.let {
                if (clean && method == TrainingMode.SWIPE && swipeRank == 1) it + 1 else it
            },
        )
    }

    fun save() = listOfNotNull(
        taps.attempts, taps.solved, taps.firstTry, taps.letters, taps.activeMs,
        swipes.attempts, swipes.solved, swipes.firstTry, swipes.letters, swipes.activeMs,
        untouched, untouchedMs, streak, longest, fastestMs, gestures, topOne, topThree, cleanSwipes,
    ).joinToString(",")

    companion object {
        fun read(value: String): TowerStats? {
            val fields = value.split(',')
            if (fields.size !in 18..19) return null
            val a = fields.mapIndexed { i, token ->
                if (i == 4 || i == 9 || i == 11) 0 else token.toIntOrNull() ?: return null
            }
            val taps = TowerPace(a[0],a[1],a[2],a[3],fields[4].toLongOrNull() ?: return null)
            val swipes = TowerPace(a[5],a[6],a[7],a[8],fields[9].toLongOrNull() ?: return null)
            // Older rounds stored these two counts separately. Their overlap
            // is known if either group is empty or covers all top-three hits.
            val clean = a.getOrNull(18) ?: when {
                swipes.firstTry == 0 || a[16] == 0 -> 0
                swipes.firstTry == a[17] -> a[16]
                a[16] == a[17] -> swipes.firstTry
                else -> null
            }
            return TowerStats(taps, swipes, a[10], fields[11].toLongOrNull() ?: return null,
                a[12],a[13],a[14],a[15],a[16],a[17],clean).takeIf {
                it.taps.valid() && it.swipes.valid() && it.untouched in 0..Int.MAX_VALUE / 15 &&
                    it.untouchedMs in 0L..it.untouched * 30000L && it.total.valid() &&
                    it.streak in 0..it.longest && it.longest in 0..it.total.firstTry &&
                    it.fastestMs in 0..30000 && it.fastestMs <= it.total.activeMs &&
                    it.gestures in 0..it.taps.attempts + it.swipes.attempts &&
                    it.topOne in 0..it.topThree && it.topThree in 0..it.gestures &&
                    (clean == null || clean in 0..minOf(swipes.firstTry, it.topOne))
            }
        }
    }
}
