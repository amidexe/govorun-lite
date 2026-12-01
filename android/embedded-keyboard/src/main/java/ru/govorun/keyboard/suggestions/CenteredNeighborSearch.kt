// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p

/** Discover nearby substitutions in the same RUP dictionary used by the IME. */
internal class CenteredNeighborSearch(private val table: RupTable) {
    data class Hit(val word: String, val count: Int, val changes: Int, val squaredDistance: Double)
    data class Result(val hits: List<Hit>, val visited: Int, val complete: Boolean)
    private data class Choice(val letter: Char, val cost: Double)

    private val rows = listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
    private val centers = buildMap {
        val offsets = listOf(0.0, .25, .75)
        for ((row, letters) in rows.withIndex()) {
            letters.forEachIndexed { column, letter -> put(letter, column + offsets[row] to row) }
        }
    }
    private val choices = centers.mapValues { (letter, center) ->
        val (x, y) = center
        val neighbors = centers.mapNotNull { (other, point) ->
            val xd = x - point.first
            val yd = y - point.second
            val squaredDistance = xd * xd + yd * yd
            Choice(other, squaredDistance).takeIf { it.cost <= 1.65 * 1.65 && other != letter }
        }.sortedWith(compareBy(Choice::cost, Choice::letter))
        listOf(Choice(letter, 0.0)) + neighbors
    }
    private val idsByLength by lazy {
        val ids = Array(15) { ArrayList<Int>() }
        for (id in 0 until table.size) {
            val length = table.russianLength(id)
            if (length in 2..14) ids[length].add(id)
        }
        ids.map { it.toIntArray() }
    }

    fun find(raw: String, visitLimit: Int = 5000, expired: () -> Boolean = { false }): Result {
        if (raw.length !in 2..14 || raw.any { !choices.containsKey(it) }) return Result(emptyList(), 0, true)
        val ids = idsByLength[raw.length]
        val found = LinkedHashMap<String, Hit>()
        val radius = if (raw.length < 5) 2 else 3
        val path = CharArray(raw.length)
        var visited = 0
        var complete = true
        fun walk(i: Int, first: Int, end: Int, changes: Int, cost: Double) {
            if (i == raw.length) {
                if (changes == 0) return
                val word = path.concatToString()
                var chosen = ids[first]
                for (offset in first + 1 until end) {
                    val candidate = ids[offset]
                    val surface = table.word(candidate)
                    val current = table.word(chosen)
                    if ((surface.all(Char::isLowerCase) && !current.all(Char::isLowerCase)) ||
                        (surface.all(Char::isLowerCase) == current.all(Char::isLowerCase) &&
                            table.frequency(candidate) > table.frequency(chosen))
                    ) chosen = candidate
                }
                found[word] = Hit(word, table.frequency(chosen), changes, cost)
                return
            }
            for (choice in choices.getValue(raw[i])) {
                if (visited == visitLimit || expired()) {
                    complete = false
                    return
                }
                val next = changes + if (choice.letter == raw[i]) 0 else 1
                if (next > radius) break
                visited++
                val start = bound(ids, first, end, i, choice.letter)
                if (start == end || table.russianLetter(ids[start], i) != choice.letter) continue
                val stop = bound(ids, start, end, i, choice.letter + 1)
                path[i] = choice.letter
                walk(i + 1, start, stop, next, cost + choice.cost)
            }
        }
        walk(0, 0, ids.size, 0, 0.0)
        val distance = found.values.sortedWith(compareBy(Hit::changes, Hit::squaredDistance)
            .thenByDescending(Hit::count).thenBy(Hit::word)).take(48)
        val frequency = found.values.sortedWith(compareBy<Hit> {
            1.5 * it.changes + 2 * it.squaredDistance - ln1p(it.count.toDouble())
        }.thenBy(Hit::word)).take(48)
        return Result((distance + frequency).distinctBy(Hit::word), visited, complete)
    }

    /** Search one omitted letter and one neighboring substitution in either order. */
    fun omissionAndNeighbor(raw: String, expired: () -> Boolean): Set<String>? {
        val ids = idsByLength[raw.length + 1]
        val matched = HashSet<String>()
        val path = CharArray(raw.length + 1)
        fun walk(input: Int, depth: Int, first: Int, end: Int, inserted: Boolean, replaced: Boolean): Boolean {
            if (expired()) return false
            if (depth == path.size) {
                if (replaced) matched.add(path.concatToString())
                return true
            }
            fun descend(letter: Char, next: Int, didInsert: Boolean, didReplace: Boolean): Boolean {
                val start = bound(ids, first, end, depth, letter)
                if (start >= end || table.russianLetter(ids[start], depth) != letter) return true
                val stop = bound(ids, start, end, depth, letter + 1)
                path[depth] = letter
                return walk(next, depth + 1, start, stop, didInsert, didReplace)
            }
            if (input < raw.length) {
                val pressed = raw[input]
                if (!descend(pressed, input + 1, inserted, replaced)) return false
                if (!replaced) for (choice in choices.getValue(pressed).drop(1)) {
                    if (!descend(choice.letter, input + 1, inserted, true)) return false
                }
            }
            if (!inserted) for (letter in choices.keys) {
                if (!descend(letter, input, true, replaced)) return false
            }
            return true
        }
        return matched.takeIf { walk(0, 0, 0, ids.size, false, false) }
    }

    private fun bound(ids: IntArray, first: Int, end: Int, depth: Int, letter: Char): Int {
        var low = first
        var high = end
        while (low < high) {
            val mid = (low + high) ushr 1
            if (table.russianLetter(ids[mid], depth) < letter) low = mid + 1 else high = mid
        }
        return low
    }
}
