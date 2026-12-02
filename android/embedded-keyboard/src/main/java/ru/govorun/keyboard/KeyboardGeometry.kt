// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.res.Configuration
import android.content.res.Resources

/** Landscape geometry measured from the owner's 1280×576 Gboard reference (1.4px/dp). */
object KeyboardGeometry {
    fun landscape(resources: Resources) = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    fun unit(width: Int, resources: Resources): Float {
        val widthUnit = (width / 393f).coerceAtLeast(.5f)
        return when {
            landscape(resources) -> resources.displayMetrics.density
            resources.configuration.smallestScreenWidthDp >= 600 -> minOf(widthUnit, resources.displayMetrics.density * 1.18f)
            else -> widthUnit
        }
    }
    fun rowHeight(unit: Float, resources: Resources) = unit * if (landscape(resources)) 52.25f / 1.4f else 56f
    internal fun dockedBottomReserve(unit: Float, resources: Resources) =
        (if (landscape(resources)) 48f * resources.displayMetrics.density else 55f * unit).toInt()
    // In the 576 px portrait reference without a number row the three main rows have a 91–92 px pitch.
    fun typingRowHeight(row: Float, numberRow: Boolean, resources: Resources) =
        if (!numberRow && !landscape(resources) && resources.configuration.smallestScreenWidthDp < 600) row * (62.25f / 56f)
        else row
    fun numberHeight(row: Float, resources: Resources) = row * if (landscape(resources)) 43f / 52.25f else 54f / 56f
    fun bottomHeight(row: Float, resources: Resources) = row * if (landscape(resources)) 1f else 59f / 56f
    fun extraHeight(unit: Float, resources: Resources) = unit * if (landscape(resources)) 3.55f / 1.4f else 7f
    fun startY(unit: Float, resources: Resources) = if (landscape(resources)) 0f else 2f * unit
    // On Gboard the first key face begins 8 dp below the suggestion strip in portrait.
    fun firstRowInset(unit: Float, resources: Resources): Float {
        val start = startY(unit, resources)
        return if (landscape(resources)) start else maxOf(start,
            8f * resources.displayMetrics.density - verticalInset(unit, resources))
    }
    fun rowEdge(unit: Float, resources: Resources, number: Boolean) = unit * if (landscape(resources)) { if (number) 2f / 1.4f else 0f } else 2f
    // The reference's number cells have a larger gap and rounded pixel widths than letter cells.
    fun numberWeights(resources: Resources) = if (landscape(resources))
        listOf(114f, 114f, 115f, 115f, 114.5f, 116f, 114.5f, 115.5f, 115.5f, 114f) else List(10) { 1f }
    fun horizontalInset(unit: Float, resources: Resources, number: Boolean) =
        unit * if (number && landscape(resources)) 4f / 1.4f else 2.5f
    fun verticalInset(unit: Float, resources: Resources) = unit * if (landscape(resources)) 1.25f else 4f
}
