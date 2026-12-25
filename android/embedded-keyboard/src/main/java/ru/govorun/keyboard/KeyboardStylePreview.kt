// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

/** Dismissing a popup and choosing an item can both try to close the same preview. */
internal class KeyboardStylePreview(
    val range: Pair<Int, Int>,
    val original: Pair<Int, Int> = range,
    val isCurrent: () -> Boolean = { false },
    restore: () -> Boolean,
) {
    private val restored by lazy(LazyThreadSafetyMode.NONE, restore)
    fun matches(start: Int, end: Int) = minOf(start, end) == range.first && maxOf(start, end) == range.second
    fun finish() = restored
}
