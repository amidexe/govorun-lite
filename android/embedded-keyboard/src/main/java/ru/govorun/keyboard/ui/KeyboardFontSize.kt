// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue

internal class KeyboardFontSize(private val context: Context) {
    private var fixedPercent = 0
    private var fixedResources: Resources? = null

    fun pixels(size: Float, unit: Float, percent: Int, maximumManualScale: Float = Float.POSITIVE_INFINITY): Float {
        val resources = if (percent == 0) context.resources else resourcesForFixedSize(percent)
        val metrics = resources.displayMetrics
        val pixels = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, metrics) * unit / metrics.density
        return if (percent == 0) pixels else pixels.coerceAtMost(size * unit * maximumManualScale)
    }

    private fun resourcesForFixedSize(percent: Int): Resources {
        val selected = percent.coerceIn(KeyboardPreferences.fontPercentages)
        if (fixedPercent != selected) {
            // Apply the platform's SP curve at the chosen scale independently of the device setting.
            val override = Configuration().apply { fontScale = selected / 100f }
            fixedResources = context.createConfigurationContext(override).resources
            fixedPercent = selected
        }
        return checkNotNull(fixedResources)
    }
}
