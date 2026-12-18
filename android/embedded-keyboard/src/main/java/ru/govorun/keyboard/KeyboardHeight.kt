// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

internal object KeyboardHeight {
    const val DEFAULT = 100
    const val STEP = 5
    val percentages = 75..150

    fun nearestSelection(percent: Int): Int {
        val offset = percent.coerceIn(percentages) - percentages.first
        return percentages.first + ((offset + STEP / 2) / STEP) * STEP
    }

    fun scale(percent: Int): Float = percent.coerceIn(percentages).toFloat() / DEFAULT
}
