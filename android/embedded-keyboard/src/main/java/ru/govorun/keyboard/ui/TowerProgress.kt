// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.random.Random
import ru.govorun.keyboard.R

/** The built-in exercises remain stable across optional downloadable packs. */
object TrainingCatalog {
    const val CAPTURE = "xy64-ms16-v1"
    // The current server protocol only issues Russian courses. Keep this immutable.
    internal val profile = TowerLanguage.RUSSIAN
    val progressSlot get() = profile.progressSlot
    val CONSENT get() = profile.consent
    // Number of words per deck. The original, unversioned ticket stops here.
    const val MAX_WORDS = 400
    const val MAX_PENDING = 8
    fun canReplay(step: Int, saved: String) = TowerProgress.restore(saved, step).over

    // The old final assignment was already ranked. Do not rank it a second time.
    fun completedPilot(saved: String?) = TowerProgress.restore(saved, MAX_WORDS).copy(finished = true).save()
    fun nextRound(step: Int, saved: String?) = TowerProgress.restore(saved, step).finish().anotherGame().save()
    fun revision(context: Context): String {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update("${profile.layoutId}\n${profile.deckSeed}\n".toByteArray())
        context.resources.openRawResource(profile.exercises).use { hash.update(it.readBytes()) }
        return hash.digest().take(10).joinToString("") { "%02x".format(it) }
    }
    fun phrases(context: Context): List<List<String>> =
        context.resources.openRawResource(profile.exercises).bufferedReader().useLines { lines ->
            lines.filter(String::isNotBlank).map { it.split(' ') }.toList()
        }

    internal fun practice(context: Context) =
        context.resources.openRawResource(R.raw.word_tower_practice).bufferedReader().useLines { rows ->
            PracticeCards(rows)
        }
}

/** A retired exercise can survive in the bundled deck or on a cached page.
 * The key is the first 8 bytes of SHA-256 of a complete, public exercise.
 * These replacements apply only to offline practice, never to an issued
 * upload ticket, a draft, the player's input or the decoder. */
internal class PracticeCards(rows: Sequence<String>) {
    private val replacements = rows.associate { row ->
        val words = row.substringAfter(' ').split(' ')
        require(words.size in 4..9 && words.count { it.length >= 3 } == 4 &&
            words.all(TrainingCatalog.profile.token::matches))
        row.substringBefore(' ').toLong() to words
    }

    fun applyTo(phrases: List<List<String>>): List<List<String>> {
        val digest = MessageDigest.getInstance("SHA-256")
        return phrases.map { words ->
            val id = ByteBuffer.wrap(digest.digest(words.joinToString(" ").toByteArray())).long
            replacements[id] ?: words
        }
    }
}

data class TrainingAttempt(
    val step: Int,
    val points: List<TrainingPoint>,
    val windowMs: Int,
    val result: Int,
    val score: String,
    val mode: TrainingMode,
    val firstRank: Int,
    val errors: Int,
    val elapsedMs: Int,
    val build: Int,
    val edition: String? = null,
    val trials: List<TrainingTrial> = emptyList(),
    val trace: String? = null,
) {
    init {
        require(step in 0 until if (edition == null) TrainingCatalog.MAX_WORDS else TowerCourse.LIMIT)
        require(trials.size <= MAX_TRIALS && points.size + trials.sumOf { it.extra.size } <= MAX_UPLOAD_POINTS)
        if (trace == null) {
            require(points.isEmpty() == (mode == TrainingMode.SKIP))
        } else {
            require(points.isEmpty() && trials.all { it.extra.isEmpty() })
            require(trials.withIndex().all { (i, t) -> t.number == i + 1 && t.rawCount in 0..MAX_RECORDING_POINTS })
            val full = trials.filter { it.verdict in TrainingTrial.MATCHED..TrainingTrial.EMPTY }
            val count = full.sumOf { it.rawCount }
            require((full.firstOrNull()?.mode ?: TrainingMode.SKIP) == mode)
            require(count <= MAX_PACKET_POINTS && trace.length == count * ENCODED_POINT_SIZE)
        }
        require((result == TIMEOUT) == (mode == TrainingMode.SKIP))
        require(result in TIMEOUT..MISSED && windowMs in 1700..12000)
        require(firstRank in 0..3 && (mode == TrainingMode.SWIPE || firstRank == 0))
        require(errors in 0..31 && elapsedMs in 0..windowMs && build>0)
    }
    companion object {
        const val TIMEOUT = 0
        const val SOLVED = 1
        const val CORRECTED = 2
        const val MISSED = 3
    }
}

/** Local checkpoint only. Keep the last few prompt indices, never words or finger data. */
internal data class TowerProgress(
    val step: Int = 0,
    val cleared: Int = 0,
    val best: Int = 0,
    val misses: Int = 0,
    val chain: Int = 0,
    val floors: List<Int> = emptyList(),
    val records: List<Int> = emptyList(),
    val stats: TowerStats = TowerStats(),
    val previous: List<TowerStats> = emptyList(),
    val finished: Boolean = false,
) {
    val level get() = levelAt(cleared)
    val nextLevel get() = if (level == LEVELS) 0 else level * STEP - cleared
    val over get() = finished || misses >= LIMIT

    // Reading and natural input take precedence over beating the clock.
    fun window(length: Int) = 5700 + 320 * length

    // A completed but unrecognized attempt advances exactly once. Keep the floor
    // unbuilt without charging a life for a possible recognition error.
    fun unrecognized(): TowerProgress {
        require(!over)
        return copy(step = step + 1, chain = 0)
    }

    fun turn(solved: Boolean, clean: Boolean = false): TowerProgress {
        require(!over)
        val restore = clean && chain == CLEAN_WORDS - 1
        val after = if (!solved) copy(step = step + 1, chain = 0, misses = misses + 1) else copy(
            step = step + 1,
            cleared = cleared + 1,
            best = maxOf(best, cleared + 1),
            floors = (floors + step).takeLast(KEPT),
            chain = if (clean && !restore) chain + 1 else 0,
            misses = if (restore && misses > 0) misses - 1 else misses,
        )
        return if (after.over) after.ranked() else after
    }

    // The first complete four-word phrase gives a beginner time to get oriented.
    val suggestSwipe get() = step == 4 && stats.taps.attempts == 4 && stats.gestures == 0

    private fun ranked() = if (cleared == 0) this else
        copy(records = (records + cleared).sortedDescending().take(PLACES))

    // An untouched prompt remains available. A completed attempt is settled
    // by the screen before it closes the round.
    fun finish() = if (over) this else copy(finished = true).ranked()

    fun anotherGame() = TowerProgress(step = step, best = best, records = records,
        previous = if (stats.total.attempts == 0) previous else (listOf(stats) + previous).take(PLACES))

    fun save(): String {
        val base = (listOf(step, cleared, best, misses, chain, floors.size) + floors + records).joinToString(",")
        if (!finished && previous.isEmpty() && stats.total.attempts == 0) return base
        return (listOf(base, if (finished) "1" else "0", stats.save()) + previous.map(TowerStats::save))
            .joinToString(";")
    }

    companion object {
        const val LIMIT = 3
        const val CLEAN_WORDS = 3
        private const val LEGACY_MAX_BOOST = 4
        const val KEPT = 6
        const val LEVELS = 10
        const val STEP = 5
        const val PLACES = 5
        fun levelAt(height:Int) = (height / STEP + 1).coerceAtMost(LEVELS)

        fun restore(saved: String?, next: Int): TowerProgress {
            require(next >= 0)
            val fresh = TowerProgress(step = next)
            if (saved == null || saved.length > 2048) return fresh
            val parts = saved.split(';')
            val n = parts[0].substringBefore(':').split(',').map { it.toIntOrNull() ?: return fresh }
            val boost = parts[0].substringAfter(':', "0").toIntOrNull() ?: return fresh
            if (n.size !in 6..6+KEPT+PLACES || n[0]!=next || n[1] !in 0..next || n[2] !in n[1]..next ||
                n[3] !in 0..minOf(LIMIT,next-n[1]) || n[4] !in 0..minOf(2,n[1])) return fresh
            if (n[5] !in 0..KEPT || n.size < 6+n[5]) return fresh
            val floors = n.subList(6,6+n[5])
            val records = n.drop(6+n[5])
            if (records.size > PLACES || records.any { it !in 1..n[2] } ||
                records.zipWithNext().any { it.first < it.second } || records.sumOf(Int::toLong)>next ||
                maxOf(records.firstOrNull() ?: 0,n[1]) != n[2]) return fresh
            if (floors.size!=minOf(n[1],KEPT) || floors.any { it !in 0 until next } ||
                floors.zipWithNext().any { it.first >= it.second }) return fresh
            if (boost !in 0..minOf(LEGACY_MAX_BOOST, n[1] / CLEAN_WORDS)) return fresh
            val base = TowerProgress(next,n[1],n[2],n[3],n[4],floors,records)
            if (parts.size == 1) return base
            if (parts.size !in 3..3+PLACES || parts[1] !in listOf("0","1")) return fresh
            val rounds = parts.drop(2).map { TowerStats.read(it) ?: return fresh }
            if (rounds.sumOf { it.total.attempts.toLong() } > next || rounds.first().total.solved > base.cleared ||
                rounds.drop(1).any { it.total.attempts == 0 || it.total.solved > base.best }) return fresh
            return base.copy(stats = rounds.first(), previous = rounds.drop(1), finished = parts[1] == "1")
        }
    }
}

/** Vertical coordinates for the current drop, independent of display density. */
internal object TowerMotion {
    // Words drift into view at a constant, readable speed. The player's release
    // starts a short fall under gravity, then a smaller single rebound.
    fun drift(elapsed: Float) = elapsed.coerceIn(0f,1f)
    fun release(elapsed: Float, motion: Float): Float {
        val start = drift(elapsed)
        val q = (motion / IMPACT).coerceIn(0f,1f)
        return start + (1f-start)*q*q
    }
    fun settle(motion:Float):Float {
        val k=((motion-IMPACT)/(1f-IMPACT)).coerceIn(0f,1f)
        return k*k*(3f-2f*k)
    }
    fun duration(elapsed:Float, hit:Boolean):Int =
        if(hit) 185+(145f*kotlin.math.sqrt(1f-drift(elapsed))).toInt() else 370
    const val IMPACT = .62f
}

/** The assigned phrase stays fixed even when recognition is wrong. */
internal class TowerDeck(
    builtIn: List<List<String>>, private val order: List<Int>, private val course: TowerCourse? = null,
    practice: PracticeCards? = null,
) {
    private val phrases = (if (course == null) builtIn else builtIn + course.additions).let {
        practice?.applyTo(it) ?: it
    }
    private val seed = order.hashCode()
    private val slots = phrases.map { line -> line.indices.filter { line[it].length>=3 } }
    init {
        require(course == null || course.order == order)
        require(order.size * 4 == TrainingCatalog.MAX_WORDS && order.distinct().size == order.size)
        require(order.all { it in phrases.indices })
        require(phrases.all { line -> line.size in 4..9 && line.all { it.length in 1..15 } })
        require(slots.all { it.size==4 })
    }
    // Reconstruct from the public assignment order, including the six visible blocks
    // across a shuffle. Never retain an ever-growing list of prompts or typed text.
    private val decks = LinkedHashMap<Int, List<Int>>()
    private fun assigned(step: Int) = step - (course?.offset ?: 0)
    private fun index(step: Int): Int {
        if (course != null) return order[course.slot(step)]
        val line = step / 4
        if (line < order.size) return order[line]
        val local = line - order.size
        val cycle = local / phrases.size
        val deck = decks.getOrPut(cycle) {
            if (decks.size == 2) decks.remove(decks.keys.first())
            // The first draw of Fisher-Yates fixes the final item. Recreate just that
            // draw to avoid a repeat across the boundary even after a cold start.
            val key = seed.toLong() + cycle
            val previous = if (cycle == 0) order.last() else Random(key - 1).nextInt(phrases.size)
            val random = Random(key)
            phrases.indices.toMutableList().also { indices ->
                for (i in indices.lastIndex downTo 1) java.util.Collections.swap(indices, i, random.nextInt(i + 1))
                if (indices.first() == previous) java.util.Collections.swap(indices, 0, 1)
            }
        }
        return deck[local % deck.size]
    }
    fun phrase(step: Int) = phrases[index(step)]
    fun position(step: Int) = slots[index(step)][assigned(step)%4]
    fun target(step: Int) = course?.labels?.get(step) ?: phrase(step)[position(step)]
    fun context(step: Int) = phrase(step).take(position(step))
}

/** The deadline covers the player's motion, never the decoder, network or a pause. */
internal class TowerTimer(val windowMs: Int, elapsedMs: Int = 0) {
    private var elapsed = elapsedMs.toLong().also { require(elapsedMs in 0..windowMs) }
    private var started: Long? = null
    fun resume(now: Long) { if (started == null) started = now }
    private fun used(now: Long) = elapsed + (started?.let { (now - it).coerceAtLeast(0) } ?: 0L)
    fun activeMillis(now: Long) = used(now).coerceIn(0L, 30000L).toInt()
    fun fraction(now: Long) = (used(now).toFloat() / windowMs).coerceIn(0f,1f)
    fun stop(now: Long) { elapsed = used(now); started = null }
}
