// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.TracePoint
import kotlin.math.abs
import kotlin.math.roundToInt

enum class TrainingMode(val wire: String, val code: Int) {
    SWIPE("swipe", 1), TAP("tap", 2), OVERLAP("overlap", 3), SKIP("skip", 0)
}

/** A short motion in a fixed Russian keyboard coordinate system. */
data class TrainingPoint(val x: Int, val y: Int, val ms: Int)

internal class TrainingInput(private val bounds: Map<Char, FloatArray>) {
    private val anchors = listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
    private fun cx(k: Char) = bounds.getValue(k).let { (it[0]+it[2])*.5 }
    private fun cy(k: Char) = bounds.getValue(k).let { (it[1]+it[3])*.5 }
    private fun center(k: Char) = anchors.withIndex().firstNotNullOf { (i, row) ->
        val j = row.indexOf(k)
        if (j<0) null else if (i==2) Pair(171.0+92.4*j,383.0) else Pair(55.0+97*j,77.0+154*i)
    }
    private fun step(row: String) = (cx(row.last())-cx(row.first()))/(row.length-1)
    private fun valid() = anchors.all { row ->
        row.all { key -> bounds[key]?.let { it.size==4 && it.all(Float::isFinite) && it[0]<it[2] && it[1]<it[3] }==true } &&
            step(row)>.01
    } && cy('ф')>cy('й') && cy('я')>cy('ф')

    /** Normalize against the *target* key, before any adjacent-key correction.
     * Taps more than a key away cannot be assigned reliably. */
    fun tap(p: TracePoint, expected: Char, elapsed: Long, capture: TrainingMotion? = null): Pair<TrainingPoint,Boolean>? {
        if (!valid() || elapsed !in 0L..30_000L || !p.x.isFinite() || !p.y.isFinite()) return null
        val row = anchors.firstOrNull { expected in it } ?: return null
        val dx = (p.x-cx(expected))/step(row)
        val dy = (p.y-cy(expected))/((cy('я')-cy('й'))*.5)
        if (abs(dx)>1.2 || abs(dy)>.96) return null
        val c = center(expected)
        val rawX = c.first + dx * if (row.length == 9) 92.4 else 97.0
        val rawY = c.second + dy * 153
        val x = (rawX * 100).roundToInt()
        val y = (rawY * 100).roundToInt()
        if (x !in 0..108000 || y !in 0..46199) return null
        if (capture != null) {
            if (rawX !in 0.0..1080.0 || rawY < 0.0 || rawY >= 462.0) return null
            capture.add(rawX, rawY, elapsed.toInt())
        }
        val box = bounds.getValue(expected)
        val inside = p.x>=box[0] && p.x<box[2] && p.y>=box[1] && p.y<box[3]
        return TrainingPoint(x,y,elapsed.toInt()) to inside
    }

    fun letter(point: TracePoint): Char? = bounds.entries.firstOrNull { (_, b) ->
        b.size == 4 && point.x >= b[0] && point.x < b[2] && point.y >= b[1] && point.y < b[3]
    }?.key

    /** Score once, after the last press. Only complete, in-corridor attempts may leave the game.
     * The neighbouring-key allowance affects game credit only, never the recorded coordinates. */
    fun wholeWord(word: String, presses: List<GamePress>, precise: Boolean = false): GameTaps? {
        if (word.length !in 3..15 || presses.size != word.length) return null
        val points = ArrayList<TrainingPoint>(word.length)
        val capture = if (precise) TrainingMotion(word.length) else null
        var slips = 0
        var slipCost = 0.0
        var adjacent = true
        for ((i, press) in presses.withIndex()) {
            val (sample, inside) = tap(press.point, word[i], press.elapsed, capture) ?: return null
            if (if (i == 0) sample.ms != 0 else sample.ms <= points.last().ms) return null
            points.add(sample)
            if (!inside) {
                slips++
                val target = center(word[i])
                val dx = (sample.x * .01 - target.first) / if (word[i] in anchors.last()) 92.4 else 97.0
                val dy = (sample.y * .01 - target.second) / 153.0
                val distanceSquared = dx * dx + dy * dy
                if (distanceSquared > 1.21) adjacent = false
                slipCost += distanceSquared
            }
        }
        if (points.last().ms < 80 || points.all { it.x == points.first().x && it.y == points.first().y }) return null
        val mode = if (presses.any { it.overlap }) TrainingMode.OVERLAP else TrainingMode.TAP
        // Two border taps can deviate less in total than one full-key slip.
        // The majority must still be exact and long words get at most two slips.
        val budget = (word.length / 4).coerceIn(1, 2) * 1.21
        return GameTaps(GameSample(mode, points, capture?.encode()), slips,
            adjacent && slips * 2 < word.length && slips <= 2 && slipCost <= budget)
    }

    /** The bottom row is inset. Interpolate the horizontal map between rows so
     * moving across the row boundary doesn't create an artificial corner. */
    fun swipe(trace: List<TracePoint>, maxMillis: Int = 4000): List<TrainingPoint>? =
        swipeSample(trace, maxMillis, precise = false)?.points

    fun swipeSample(trace: List<TracePoint>, maxMillis: Int, precise: Boolean): GameSample? {
        val maximum = if (precise) MAX_RECORDING_POINTS else MAX_WORD_SWIPE_POINTS
        if (trace.size !in 3..maximum || !valid()) return null
        val capture = if (precise) TrainingMotion(trace.size) else null
        val y0 = cy('й'); val y1 = cy('ф'); val y2 = cy('я')
        val x0 = cx('й'); val x2 = cx('я')
        val a = 97.0 / step(anchors.first()); val b = 92.4 / step(anchors.last())
        val result = ArrayList<TrainingPoint>(trace.size)
        var distinct = 0
        for (pt in trace) {
            if (!pt.x.isFinite() || !pt.y.isFinite() || !pt.time.isFinite()) return null
            val mix = ((pt.y-y1)/(y2-y1)).coerceIn(0.0,1.0)
            val u = (55+(pt.x-x0)*a)*(1-mix)+(171+(pt.x-x2)*b)*mix
            val v = if (pt.y<=y1) 77+154*(pt.y-y0)/(y1-y0) else 231+152*(pt.y-y1)/(y2-y1)
            val x=(u*100).roundToInt()
            val y=(v*100).roundToInt()
            val t=(pt.time-trace.first().time).roundToInt()
            if (x !in -22000..130000 || y !in -38000..80000 || t !in 0..maxMillis) return null
            val last=result.lastOrNull()
            if (last == null && (y !in 0..46199 || x !in 0..108000)) return null
            if (last!=null && last.ms>t) return null
            if (last==null || last.ms<t) distinct++
            if (capture != null) {
                if (u !in -220.0..1300.0 || v !in -380.0..800.0 || pt.time - trace.first().time != t.toDouble()) return null
                if (last == null && (u !in 0.0..1080.0 || v < 0.0 || v >= 462.0)) return null
                capture.add(u, v, t)
            }
            // The compact list is for the game's own scoring only in full mode.
            val point=TrainingPoint(x,y,t)
            if (last!=point) result.add(point)
        }
        if (distinct<3 || result.last().ms<80 || result.all { it.x==result[0].x && it.y==result[0].y }) return null
        return GameSample(TrainingMode.SWIPE, result, capture?.encode())
    }

    /**
     * Game-only credit when the decoder misses a clearly drawn assignment.
     * Short words still require a half-key corridor. On a longer stroke,
     * also allow rounded bends when the complete trajectory agrees.
     * Never supply the prompt to the decoder or alter its ranking.
     */
    fun follows(word: String, points: List<TrainingPoint>): Boolean {
        if (word.length !in 3..15 || points.size !in 3..MAX_RECORDING_POINTS) return false
        val route = word.filterIndexed { i,c -> i==0 || c!=word[i-1] }.map { center(it) }
        if (route.size<2) return false
        if (strictRoute(route,points)) return true
        return route.size >= 8 && TowerStroke.matches(route, points)
    }

    private fun strictRoute(route: List<Pair<Double,Double>>, points: List<TrainingPoint>): Boolean {
        var position=0
        var furthest=0.0
        for ((i,p) in points.withIndex()) {
            val a=route[position]
            val x=(p.x*.01-a.first)/97
            val y=(p.y*.01-a.second)/154
            val here=x*x+y*y <= .25
            if (i==0 || position==route.lastIndex) {
                if (!here) return false
                continue
            }
            val b=route[position+1]
            val dx=(b.first-a.first)/97
            val dy=(b.second-a.second)/154
            if ((x-dx)*(x-dx)+(y-dy)*(y-dy)<=.25) {
                position++
                furthest=0.0
                continue
            }
            val length=dx*dx+dy*dy
            val projection=((x*dx+y*dy)/length).coerceIn(0.0,1.0)
            val ex=x-projection*dx
            val ey=y-projection*dy
            val back=furthest-projection
            if (ex*ex+ey*ey>.25 || (back>0 && back*back*length>.25)) return false
            furthest=maxOf(furthest,projection)
        }
        return position==route.lastIndex
    }
}


internal data class GamePress(val point: TracePoint, val elapsed: Long, val overlap: Boolean)
internal data class GameSample(val mode: TrainingMode, val points: List<TrainingPoint>, val trace: String? = null)
internal data class GameTaps(val sample: GameSample, val slips: Int, val accepted: Boolean)

/** Active time since the first press, excluding time on pause or in another app. */
internal class TapClock {
    private var start: Long? = null
    private var pause: Long? = null

    fun reset() {
        start = null
        pause = null
    }

    fun mark(now: Long) {
        if (start == null) start = now
    }

    fun suspendAt(now: Long) {
        if (start != null && pause == null) pause = now
    }

    fun resumeAt(now: Long) {
        val since = pause ?: return
        start = checkNotNull(start) + (now - since).coerceAtLeast(0L)
        pause = null
    }

    fun elapsed(at: Long): Long = start?.let { (pause ?: at) - it } ?: 0L
}

/** Thumb presses may overlap and lift in the opposite order. Keep the down
 * order and discard drags, long holds and system-cancelled sequences. */
internal class TrainingContacts(private val slop: Float) {
    private class Press(val id: Int, val x: Float, val y: Float, val point: TracePoint) {
        var up = false
        var valid = true
    }

    private val pending = ArrayDeque<Press>(4)
    val size get() = pending.size
    fun reset() = pending.clear()

    fun press(id: Int, x: Float, y: Float, point: TracePoint): Boolean {
        if (pending.size >= 4 || pending.any { !it.up && it.id == id } ||
            pending.count { !it.up } >= 2) return false
        pending.addLast(Press(id, x, y, point))
        return true
    }

    fun move(id: Int, x: Float, y: Float, at: Long) {
        val p = pending.firstOrNull { !it.up && it.id == id } ?: return
        if (kotlin.math.hypot(x - p.x, y - p.y) > slop || at - p.point.time !in 0.0..700.0) {
            p.valid = false
        }
    }

    fun release(id: Int, deliver: (TracePoint) -> Unit) {
        pending.firstOrNull { !it.up && it.id == id }?.up = true
        while (pending.firstOrNull()?.up == true) {
            val p = pending.removeFirst()
            if (p.valid) deliver(p.point)
        }
    }
}
