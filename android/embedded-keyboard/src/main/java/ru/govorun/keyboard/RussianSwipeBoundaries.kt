// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import kotlin.math.hypot
import ru.govorun.swipecore.WordIndex

/** Restore a hyphen when a single gesture follows an attested compound with distinct geometry. */
internal class RussianSwipeBoundaries(private val bounds: Map<Char, FloatArray>) {
    private data class Point(val x: Double, val y: Double) {
        fun distance(other: Point) = hypot(x - other.x, y - other.y)
    }

    private data class Compound(val word: String, val spelling: String, val frequency: Int)

    private val key = bounds.values.first()
    private val width = (key[2] - key[0]).toDouble()
    private val height = (key[3] - key[1]).toDouble()
    private fun point(x: Double, y: Double) = Point(x / width, y / height)
    private val centers = bounds.mapValues { (_, box) -> point((box[0] + box[2]) / 2.0, (box[1] + box[3]) / 2.0) }

    fun preferred(trace: List<TracePoint>, ordinary: String, alternatives: Sequence<String>, compounds: Map<String, Int>,
        permitted: (String) -> Boolean): String? {
        if (trace.size < 2) return null
        val startPoint = point(trace.first().x, trace.first().y)
        val endPoint = point(trace.last().x, trace.last().y)
        val first = endpoint(trace.first(), startPoint) ?: return null
        val last = endpoint(trace.last(), endPoint) ?: return null
        val matching = compounds.mapNotNull { (word, count) ->
            val letters = spelling(word)
            if (letters.length >= MIN_WORD_LENGTH && letters.first() == first && letters.last() == last) {
                Compound(word, letters, count)
            } else null
        }
        if (matching.isEmpty()) return null
        val actual = profile(trace.map { point(it.x, it.y) }) ?: return null
        val start = centers.getValue(first)
        val end = centers.getValue(last)
        // A gesture can stay to the same side of both keys without changing its shape.
        val shift = Point(((startPoint.x - start.x) + (endPoint.x - end.x)) / 2,
            ((startPoint.y - start.y) + (endPoint.y - end.y)) / 2)

        fun distance(letters: CharSequence): Double {
            val sharedShift = shift.takeIf { letters.firstOrNull() == first && letters.lastOrNull() == last }
            return distance(actual, letters, sharedShift)
        }

        val ordinaryDistance = distance(spelling(ordinary))
        if (ordinaryDistance < MIN_SWAPPED_GAP || alternatives.any { distance(spelling(it)) < MIN_SWAPPED_GAP }) return null
        val matches = mutableMapOf<String, Double>()
        for ((word, letters) in matching) {
            val gap = distance(letters)
            if (gap <= MAX_DISTANCE && permitted(word)) matches[word] = gap
        }
        winner(matches, ordinaryDistance, MIN_GAP)?.let { return it }

        val swapped = mutableMapOf<String, Double>()
        for ((word, spelling, count) in matching) {
            if (count < MIN_SWAPPED_FREQUENCY) continue
            val letters = StringBuilder(spelling)
            var best = Double.POSITIVE_INFINITY
            for (i in 1 until letters.lastIndex - 1) {
                val a = letters[i]
                val b = letters[i + 1]
                if (a == b) continue
                letters.setCharAt(i, b)
                letters.setCharAt(i + 1, a)
                best = minOf(best, distance(letters))
                letters.setCharAt(i, a)
                letters.setCharAt(i + 1, b)
            }
            if (best <= MAX_SWAPPED_DISTANCE && permitted(word)) swapped[word] = best
        }
        val edited = winner(swapped, ordinaryDistance, MIN_SWAPPED_GAP) ?: return null
        val competing = matches.asSequence().filter { it.key != edited }.minOfOrNull { it.value }
        return edited.takeIf { competing == null || competing - swapped.getValue(edited) >= MIN_GAP }
    }

    /** Confirm a model winner against the ordinary word even when the lift is just outside its key. */
    fun favors(trace: List<TracePoint>, compound: String, ordinary: String): Boolean {
        val points = trace.map { point(it.x, it.y) }
        val actual = profile(points) ?: return false
        return distance(actual, spelling(compound)) < distance(actual, spelling(ordinary))
    }

    private fun spelling(word: String) = WordIndex.fold(word.replace("-", ""))

    private fun distance(actual: List<Point>, letters: CharSequence, shift: Point? = null): Double {
        val template = profile(letters.map { centers[it] ?: return Double.POSITIVE_INFINITY }) ?: return Double.POSITIVE_INFINITY
        val centered = actual.indices.sumOf { actual[it].distance(template[it]) }
        if (shift == null) return centered / actual.size
        val shifted = actual.indices.sumOf { i ->
            val target = template[i]
            actual[i].distance(Point(target.x + shift.x, target.y + shift.y))
        }
        return minOf(centered, shifted) / actual.size
    }

    private fun endpoint(contact: TracePoint, normalized: Point): Char? =
        bounds.asSequence().filter { (_, box) ->
            contact.x >= box[0] && contact.x <= box[2] && contact.y >= box[1] && contact.y <= box[3]
        }.minByOrNull { (letter, _) -> normalized.distance(centers.getValue(letter)) }?.key

    private fun winner(matches: Map<String, Double>, ordinaryDistance: Double, gap: Double): String? {
        val best = matches.minByOrNull { it.value } ?: return null
        val other = matches.asSequence().filter { it.key != best.key }.minOfOrNull { it.value } ?: ordinaryDistance
        return best.key.takeIf { minOf(ordinaryDistance, other) - best.value >= gap }
    }

    /** Sample the same fraction of path length regardless of the finger's speed or event cadence. */
    private fun profile(points: List<Point>): List<Point>? {
        if (points.size < 2) return null
        val lengths = DoubleArray(points.size)
        for (i in 1 until points.size) lengths[i] = lengths[i - 1] + points[i - 1].distance(points[i])
        val total = lengths.last()
        if (total < MIN_LENGTH) return null
        var index = 1
        return List(SAMPLES) { sample ->
            val at = total * sample / (SAMPLES - 1)
            while (index < lengths.lastIndex && (lengths[index] < at || lengths[index] == lengths[index - 1])) index++
            val span = lengths[index] - lengths[index - 1]
            val ratio = if (span == 0.0) 0.0 else (at - lengths[index - 1]) / span
            val start = points[index - 1]
            val end = points[index]
            Point(start.x + (end.x - start.x) * ratio, start.y + (end.y - start.y) * ratio)
        }
    }

    companion object {
        private const val SAMPLES = 32
        private const val MIN_LENGTH = 5.0
        private const val MIN_WORD_LENGTH = 6
        private const val MAX_DISTANCE = .47
        private const val MAX_SWAPPED_DISTANCE = .45
        private const val MIN_GAP = .16
        private const val MIN_SWAPPED_GAP = .13
        private const val MIN_SWAPPED_FREQUENCY = 100
    }
}
