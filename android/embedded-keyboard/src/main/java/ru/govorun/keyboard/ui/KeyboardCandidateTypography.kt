// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.widget.Button
import android.widget.TextView

internal object KeyboardCandidateTypography {
    const val SIZE_SP = 16f

    fun apply(button: Button) {
        button.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
        button.textSize = SIZE_SP
        button.textScaleX = 1f
    }

}
