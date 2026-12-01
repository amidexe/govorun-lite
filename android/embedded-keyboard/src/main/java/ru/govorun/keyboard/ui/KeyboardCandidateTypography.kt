// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.util.TypedValue
import android.widget.Button
import android.widget.TextView

internal object KeyboardCandidateTypography {
    const val SIZE_SP = 17f
    fun apply(button: Button, percent: Int) {
        val resources = button.resources
        button.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX,
            KeyboardPreferences.fontPixels(SIZE_SP, resources.displayMetrics.density, resources, percent))
        button.textScaleX = 1f
    }

}
