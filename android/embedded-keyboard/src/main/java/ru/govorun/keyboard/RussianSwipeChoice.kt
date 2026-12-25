// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import java.nio.ByteBuffer
import java.io.InputStream
import ru.govorun.swipecore.SwipeCandidate
import ru.govorun.keyboard.suggestions.MIN_COMMON_TAP_COUNT

/** Dictionary IDs are meaningful only for the exact, verified words.dat used by the context index. */
internal class SwipeExclusions private constructor(private val ids: IntArray) {
    operator fun contains(id: Int) = id >= 0 && ids.binarySearch(id) >= 0

    companion object {
        const val ASSET = "keyboard/russian-swipe-exclusions.bin"

        fun read(input: InputStream, expectedDigest: ByteArray): SwipeExclusions {
            val bytes = input.readBytes()
            require(bytes.size in 36..40032 && bytes.size % 4 == 0) { "Invalid swipe exclusion index" }
            val buffer = ByteBuffer.wrap(bytes)
            val digest = ByteArray(32).also { buffer.get(it) }
            require(digest.contentEquals(expectedDigest)) { "Wrong swipe dictionary" }
            val ids = IntArray(buffer.remaining() / 4) { buffer.int }
            require(ids.first() >= 0 && (1 until ids.size).all { ids[it - 1] < ids[it] })
            return SwipeExclusions(ids)
        }
    }
}

/** Check both contact and the first part of a stroke. Integrate time rather than
 * counting samples, so a batched event or a faster touch sensor adds no votes. */
private fun initialPosition(points: List<TracePoint>): TracePoint? {
    val start = points.firstOrNull() ?: return null
    val window = 40.0
    if (points.last().time - start.time < window * 2) return null
    var x = 0.0
    var y = 0.0
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        if (b.time < a.time) return null
        if (b.time == a.time) continue
        val span = minOf(b.time, start.time + window) - a.time
        val mid = .5 * span / (b.time - a.time)
        x += span * (a.x + (b.x - a.x) * mid)
        y += span * (a.y + (b.y - a.y) * mid)
        if (b.time >= start.time + window) return TracePoint(x / window, y / window, start.time + window / 2)
    }
    return null
}

private fun centered(point: TracePoint, box: FloatArray, radius: Double = .5): Boolean {
    val w = box[2] - box[0]
    val h = box[3] - box[1]
    if (w <= 0f || h <= 0f) return false
    val x = (point.x - (box[0] + box[2]) * .5) / w
    val y = (point.y - (box[1] + box[3]) * .5) / h
    return x * x + y * y <= radius * radius
}

/** Check the disputed segment of two readings with a shared tail. A
 * substitution needs two distinct hits and an incompatible rival path.
 * A shortcut needs central hits on both sides of the skipped turn as well.
 * Leave the last two letters to the existing ending decision. */
internal fun confirmsSwipeSegment(
    original: String, replacement: String, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
): Boolean {
    val omitted = original.length - replacement.length
    if (omitted !in 0..2 || original.length < 4 || points.size !in original.length..8193) return false
    val start = replacement.indices.firstOrNull { original[it] != replacement[it] } ?: return false
    val tail = start + if (omitted == 0) 2 else omitted
    if (tail + 2 > original.length ||
        !original.regionMatches(tail, replacement, tail - omitted, original.length - tail)) return false
    val segment = if (omitted == 0) {
        if (original[start + 1] == replacement[start + 1] || original[start] == original[start + 1] ||
            replacement[start] == replacement[start + 1] || replacement.any { it !in bounds }) return false
        start until tail
    } else {
        if (start == 0 || original.length < 5 || omitted == 2 && original[start] == original[start + 1]) return false
        val from = original[start - 1]
        val to = original[tail]
        for (i in start until tail) {
            val key = original[i]
            if (key == from || key == to || passesThrough(from, key, to, bounds)) return false
        }
        start - 1..tail
    }
    fun fits(word: String, strict: Boolean): Boolean {
        var index = 0
        var key = bounds[word[0]] ?: return false
        for (point in points) {
            val radius = if (strict && index in segment) .5 else 1.0
            if (!centered(point, key, radius)) continue
            if (++index == word.length) return true
            key = bounds[word[index]] ?: return false
        }
        return false
    }
    return fits(original, true) && (omitted > 0 || !fits(replacement, false))
}

/** A close visible alternative can recover a clear start, but one noisy
 * DOWN event must not decide the word. Never pull a new spelling into view. */
internal fun openingKeyChoice(
    candidates: List<SwipeCandidate>, visible: List<String>, points: List<TracePoint>,
    bounds: Map<Char, FloatArray>, count: (String) -> Int, ordinary: (String) -> Boolean,
): String? {
    val first = candidates.firstOrNull() ?: return null
    val word = first.word
    if (first.id < 0 || word.length < 3 || visible.firstOrNull() != word) return null
    val lead = bounds[word.first()] ?: return null
    val down = points.firstOrNull() ?: return null
    if (centered(down, lead)) return null
    for (i in 1 until minOf(3, candidates.size)) {
        val next = candidates[i]
        val other = next.word
        if (first.score - next.score !in 0.0..1.0) break
        if (next.id < 0 || other.length != word.length || other.first() == word.first() ||
            other.last() != word.last() || other !in visible) continue
        val key = bounds[other.first()] ?: continue
        if (!centered(down, key)) continue
        val early = initialPosition(points) ?: return null
        if (centered(early, lead) || !centered(early, key)) return null
        val base = count(word)
        return other.takeIf { base > 0 && 2L * count(it) >= base && ordinary(it) }
    }
    return null
}

/** When the two best swipe spellings disagree only on a final vowel,
 * the smaller tap dictionary can hide the runner-up. Offer that spelling
 * only in slot three and only if the visible list supports the same stem.
 * A later context or path correction may have moved the raw winner to #2. */
internal fun List<String>.withCloseEnding(first: String, other: String, gap: Double): List<String> {
    if (size < 2 || first != this[0] && first != this[1] || other in this ||
        first.length !in 5..14 || first.length != other.length || gap !in 0.0..0.5
    ) return this
    val vowels = "аеёиоуыэюя"
    val stem = first.lastIndex
    if (first.last() !in vowels || other.last() !in vowels || !other.regionMatches(0, first, 0, stem)) return this
    if (count { it.length in stem..(stem + 2) && it.regionMatches(0, first, 0, stem) } < 2) return this
    return listOf(this[0], this[1], other)
}

/** With no intervening key, one and two consecutive instances can have the same stroke. */
internal fun sameSwipeKeys(a: String, b: String): Boolean {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val key = a[i]
        if (key != b[j]) return false
        while (i < a.length && a[i] == key) i++
        while (j < b.length && b[j] == key) j++
    }
    return i == a.length && j == b.length
}

/** At the start of a phrase the entire shortlist can be tied on the
 * same turn. One alternative alone is insufficient evidence to promote
 * a frequent word. Repeated letters do not require a separate key. */
internal fun ambiguousTurnChoice(
    candidates: List<SwipeCandidate>, visible: List<String>, current: String,
    count: (String) -> Int, ordinary: (String) -> Boolean,
): String? {
    if (visible.size != 3 || candidates.size < 3 || current != visible[0] && current != visible[1] ||
        candidates[0].score - candidates[2].score !in 0.0..0.5) return null
    for (i in 0..2) {
        if (candidates[i].id < 0 || candidates[i].word != visible[i]) return null
    }
    fun keys(word: String) = word.filterIndexed { i, c -> i == 0 || word[i - 1] != c }
    val a = keys(visible[0])
    val b = keys(visible[1])
    val c = keys(visible[2])
    if (a.length < 3 || a.length != b.length || a.length != c.length) return null
    val turn = a.indices.firstOrNull { a[it] != b[it] } ?: return null
    if (turn == 0 || turn == a.lastIndex || c[turn] == a[turn] || c[turn] == b[turn] ||
        a.indices.any { it != turn && (a[it] != b[it] || a[it] != c[it]) }) return null
    var best = 0
    var runner = 0
    var word = current
    for (surface in visible) {
        val n = count(surface)
        if (n <= 0) return null
        if (n > best) {
            runner = best
            best = n
            word = surface
        } else runner = maxOf(runner, n)
    }
    return word.takeIf { it != current && best >= MIN_COMMON_TAP_COUNT && best >= 10L * runner && ordinary(it) }
}

internal fun repeatEvidence(current: Double, alternate: Double, knownFirst: Boolean): Double {
    val spelling = if (current <= 0.1 && !knownFirst) 4.0 else 0.0
    val context = if (alternate >= 1.2 && alternate - current >= 0.95) 4.0 * (alternate - current) else 0.0
    return spelling + context
}

internal fun repeatedLetterChoice(
    candidates: List<SwipeCandidate>,
    boosts: Map<String, Double>,
    known: (String) -> Boolean,
    allowed: (String) -> Boolean,
): String? {
    val first = candidates.firstOrNull() ?: return null
    if (first.id < 0 || !allowed(first.word)) return null
    var best = first.score
    var preferred: String? = null
    for (index in 1 until minOf(10, candidates.size)) {
        val other = candidates[index]
        if (other.id < 0 || first.word.length == other.word.length ||
            !sameSwipeKeys(first.word, other.word) || !known(other.word) || !allowed(other.word)) continue
        val current = boosts[first.word] ?: 0.0
        val alternate = boosts[other.word] ?: 0.0
        // A separate orthographic vocabulary provides evidence for missing double letters.
        val score = other.score + repeatEvidence(current, alternate, known(first.word))
        if (score > best) {
            preferred = other.word
            best = score
        }
    }
    return preferred
}
