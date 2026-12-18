// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import kotlin.math.abs

/** Recover the spelling indicated by a deliberate loop on a letter key. */
internal fun swipeRepeatedSpelling(points: List<TracePoint>, bounds: Map<Char, FloatArray>): String? {
    if (points.size !in 10..320) return null
    val loop = findKeyLoop(points, bounds) ?: return null
    val shortened = points.take(loop.first + 1) + points.drop(loop.last + 1)
    val spelling = swipeAnchorWord(shortened, bounds, tolerance = .2) ?: return null
    val index = spelling.indexOf(loop.key)
    if (index <= 0 || index >= spelling.lastIndex || index != spelling.lastIndexOf(loop.key)) return null
    return spelling.substring(0, index) + loop.key + spelling.substring(index)
}

private data class KeyLoop(val key: Char, val first: Int, val last: Int)

private fun findKeyLoop(points: List<TracePoint>, bounds: Map<Char, FloatArray>): KeyLoop? {
    var found: KeyLoop? = null
    var index = 1
    while (index < points.lastIndex - 4) {
        val start = points[index]
        val foundKey = found?.key
        val key = bounds.entries.firstOrNull { (letter, box) ->
            letter != foundKey && nearCenter(start, box)
        }
        val end = key?.let { loopEnd(points, index, it.value) }
        if (key != null && end != null) {
            if (found != null) return null
            found = KeyLoop(key.key, index, end)
            index = end
        }
        index++
    }
    return found
}

private fun nearCenter(point: TracePoint, box: FloatArray): Boolean =
    abs(point.x - (box[0] + box[2]) / 2.0) <= (box[2] - box[0]) * .26 &&
        abs(point.y - (box[1] + box[3]) / 2.0) <= (box[3] - box[1]) * .26

private fun loopEnd(points: List<TracePoint>, first: Int, box: FloatArray): Int? {
    val width = box[2] - box[0]
    val height = box[3] - box[1]
    val start = points[first]
    var oldX = 0.0
    var oldY = 0.0
    var twiceArea = 0.0
    for (index in first + 1 until points.lastIndex) {
        val point = points[index]
        if (point.time - start.time > 220 ||
            point.x < box[0] - .12 * width || point.x > box[2] + .12 * width ||
            point.y < box[1] - .12 * height || point.y > box[3] + .12 * height
        ) return null
        val x = (point.x - start.x) / width
        val y = (point.y - start.y) / height
        twiceArea += oldX * y - oldY * x
        if (point.time - start.time >= 40 && abs(twiceArea) >= .27 &&
            x * x + y * y <= .20 * .20 && nearCenter(point, box)
        ) return index
        oldX = x
        oldY = y
    }
    return null
}
