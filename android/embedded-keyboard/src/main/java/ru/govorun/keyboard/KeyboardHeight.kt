// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import kotlin.math.roundToInt

internal object KeyboardHeight {
    const val DEFAULT = 100
    const val STEP = 5
    val percentages = 75..150

    fun nearestSelection(percent: Int): Int {
        val offset = percent.coerceIn(percentages) - percentages.first
        return percentages.first + ((offset + STEP / 2) / STEP) * STEP
    }

    // Resizable panel above the navigation footer, measured on the same display.
    private const val REFERENCE_DEFAULT_PX = 832
    private const val REFERENCE_MINIMUM_PX = 629
    private const val REFERENCE_MAXIMUM_PX = 1238
    private const val LAST_WHOLE_PERCENT_BELOW_MAXIMUM = REFERENCE_MAXIMUM_PX * DEFAULT / REFERENCE_DEFAULT_PX
    // At maximum each letter row gained 103 px of the 406 px panel increase.
    private const val EXPANSION_PER_LETTER_ROW = 103f / (REFERENCE_MAXIMUM_PX - REFERENCE_DEFAULT_PX)

    // Minimum, then each whole percentage from 76 to 100. Pitch is measured
    // at each transition because the rendered row starts round independently.
    private val firstPitches = intArrayOf(
        114, 115, 117, 119, 121, 123, 125, 127, 130, 132, 134, 136, 138,
        140, 142, 144, 146, 148, 151, 153, 155, 157, 159, 161, 163, 165,
    )
    private val secondPitches = intArrayOf(
        114, 115, 117, 119, 121, 124, 126, 128, 130, 132, 134, 136, 138,
        140, 142, 145, 147, 149, 151, 153, 155, 157, 159, 161, 164, 166,
    )
    private val thirdPitches = intArrayOf(
        114, 115, 118, 120, 122, 124, 126, 128, 130, 132, 134, 137, 139,
        141, 143, 145, 147, 149, 151, 153, 155, 158, 160, 162, 164, 166,
    )
    private val bottomHeights = intArrayOf(
        88, 88, 90, 92, 94, 96, 98, 100, 102, 104, 106, 108, 110,
        112, 114, 116, 118, 120, 122, 124, 126, 128, 130, 132, 134, 136,
    )
    // Visible ink bounds of the Ф label at each resize position.
    private val glyphHeights = intArrayOf(
        47, 47, 48, 48, 49, 50, 51, 52, 52, 53, 53, 55, 56,
        56, 57, 58, 59, 60, 60, 61, 62, 63, 64, 65, 65, 66,
    )
    private val glyphWidths = intArrayOf(
        31, 31, 32, 33, 33, 34, 34, 35, 35, 36, 36, 36, 37,
        37, 38, 38, 39, 40, 40, 41, 41, 42, 42, 43, 44, 44,
    )

    private fun panelPixels(defaultPixels: Int, percent: Int): Int {
        val selected = percent.coerceIn(percentages)
        val minimum = (defaultPixels.toDouble() * REFERENCE_MINIMUM_PX / REFERENCE_DEFAULT_PX).roundToInt()
        val maximum = (defaultPixels.toDouble() * REFERENCE_MAXIMUM_PX / REFERENCE_DEFAULT_PX).roundToInt()
        val lastWholePercent = LAST_WHOLE_PERCENT_BELOW_MAXIMUM
        if (selected <= lastWholePercent) {
            return (defaultPixels.toDouble() * selected / DEFAULT).roundToInt().coerceAtLeast(minimum)
        }
        // The measured limit is slightly below 150%. Give each remaining setting its own step up to it.
        val lastWholeHeight = (defaultPixels.toDouble() * lastWholePercent / DEFAULT).roundToInt()
        val fraction = (selected - lastWholePercent).toDouble() / (percentages.last - lastWholePercent)
        return lastWholeHeight + ((maximum - lastWholeHeight) * fraction).roundToInt()
    }

    fun surfacePixels(
        unscaledSurface: Int, toolbar: Int, bottomReserve: Int, footer: Int, adjustment: Int, percent: Int,
    ): Int {
        val referencePanel = unscaledSurface + toolbar + (bottomReserve - footer).coerceAtLeast(0) - adjustment
        val delta = panelPixels(referencePanel, percent) - referencePanel
        return (unscaledSurface + delta).coerceAtLeast(1)
    }

    data class Rows(val first: Float, val second: Float, val third: Float, val bottom: Float) {
        val letterHeight get() = first + second + third
    }

    fun portraitLetterRows(defaultPitch: Float, defaultBottom: Float, panelDelta: Int, percent: Int): Rows {
        if (percent >= DEFAULT) {
            val extra = panelDelta * EXPANSION_PER_LETTER_ROW
            val pitch = defaultPitch + extra
            return Rows(pitch, pitch, pitch, defaultBottom + panelDelta - 3f * extra)
        }
        val index = reductionIndex(percent)
        val firstDelta = firstPitches[index] - firstPitches.last()
        val secondDelta = secondPitches[index] - secondPitches.last()
        val thirdDelta = thirdPitches[index] - thirdPitches.last()
        val bottomDelta = bottomHeights[index] - bottomHeights.last()
        val referenceDelta = firstDelta + secondDelta + thirdDelta + bottomDelta
        val scale = panelDelta.toFloat() / referenceDelta
        return Rows(
            defaultPitch + firstDelta * scale, defaultPitch + secondDelta * scale,
            defaultPitch + thirdDelta * scale, defaultBottom + bottomDelta * scale,
        )
    }

    fun keyLabelScale(percent: Int): Float {
        val index = reductionIndex(percent)
        return (glyphHeights[index].toFloat() / glyphHeights.last() +
            glyphWidths[index].toFloat() / glyphWidths.last()) / 2f
    }

    private fun reductionIndex(percent: Int) = percent.coerceIn(percentages.first, DEFAULT) - percentages.first
}
