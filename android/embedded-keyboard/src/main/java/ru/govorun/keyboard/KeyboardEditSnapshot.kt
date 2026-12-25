// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

internal data class KeyboardEditTarget(val start: Int, val text: String) {
    val end get() = start + text.length
    val trimmed = text.trim()
    fun belowMinimum(minimum: Int) = trimmed.isNotEmpty() && trimmed.codePointCount(0, trimmed.length) < minimum
}

internal data class KeyboardEditSnapshot(val text: String, val offset: Int, val start: Int, val end: Int,
                            val styles: List<IntRange>, val limit: Int) {
    val selection get() = (offset + start) to (offset + end)
    val hasSelection get() = start != end

    fun target(maximum: Int): KeyboardEditTarget? {
        val from: Int
        val until: Int
        if (hasSelection) {
            from = minOf(start, end)
            until = maxOf(start, end)
        } else {
            val previousBreak = maxOf(text.lastIndexOf('\n', start - 1), text.lastIndexOf('\r', start - 1))
            if (previousBreak < 0 && offset > 0) return null
            from = previousBreak + 1
            until = text.indexOfAny(LINE_BREAKS, start).takeIf { it >= 0 }
                ?: text.length.takeIf { it - start < limit } ?: return null
        }
        val value = text.substring(from, until)
        val trimmed = value.trim()
        return KeyboardEditTarget(offset + from, value).takeIf { trimmed.codePointCount(0, trimmed.length) <= maximum }
    }

    // A short continuation can use the preceding confirmed dictation, never an arbitrary typed prefix.
    fun voiceTarget(latest: KeyboardEditTarget, previous: KeyboardEditTarget?, minimum: Int, maximum: Int): KeyboardEditTarget {
        if (previous == null || !latest.belowMinimum(minimum) || previous.end != latest.start ||
            previous.start < offset || hasSelection || selection.first != latest.end ||
            previous.text.indexOfAny(LINE_BREAKS) >= 0 || latest.text.indexOfAny(LINE_BREAKS) >= 0 ||
            !contains(previous) || !contains(latest) || formatted(previous.start, latest.end)) return latest
        val combined = KeyboardEditTarget(previous.start, previous.text + latest.text)
        return combined.takeIf { it.trimmed.codePointCount(0, it.trimmed.length) <= maximum } ?: latest
    }

    fun wholeField(maximum: Int): KeyboardEditTarget? {
        if (offset != 0 || text.length >= limit) return null
        return KeyboardEditTarget(0, text).takeIf { it.trimmed.codePointCount(0, it.trimmed.length) <= maximum }
    }

    fun contains(value: KeyboardEditTarget) = text.regionMatches(value.start - offset, value.text, 0, value.text.length)
    fun formatted(from: Int, until: Int) = styles.any { it.first < until - offset && it.last >= from - offset }

}

private val LINE_BREAKS = charArrayOf('\n', '\r')
