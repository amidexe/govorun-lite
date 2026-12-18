// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.Palette

internal data class CandidateButtonStyle(val suggestion: Boolean, val recommended: Boolean, val icon: Int?, val palette: Palette,
    val face: Typeface, val scale: Float, val unit: Float, val fixedSlot: Boolean) {
    fun applyTo(button: CandidateButton) {
        if (suggestion) KeyboardCandidateTypography.apply(button)
        else button.textSize = 15f
        button.typeface = if (recommended) Typeface.create(face, 600, false) else face
        button.ellipsize = if (suggestion) null else TextUtils.TruncateAt.END
        button.minWidth = (48 * unit).roundToInt()
        val paddingUnits = when {
            fixedSlot -> 3
            suggestion -> 11
            else -> 8
        }
        val padding = (paddingUnits * unit).roundToInt()
        button.setTextColor(palette.text)
        val drawable = icon?.let(button.context::getDrawable)?.mutate()
        val side = (18 * unit).roundToInt()
        drawable?.setBounds(0, 0, side, side)
        drawable?.setTint(palette.muted)
        button.setCompoundDrawablesRelative(drawable, null, null, null)
        button.background = when {
            suggestion -> wordPressBackground(palette.text, unit)
            icon == null -> RippleDrawable(ColorStateList.valueOf(palette.pressed), null,
                Appearance.background(Color.WHITE, 0f))
            else -> null
        }
        button.setPadding(padding, 0, padding, 0)
    }

    private fun wordPressBackground(textColor: Int, unit: Float): StateListDrawable {
        val tint = ColorUtils.setAlphaComponent(textColor, (Color.alpha(textColor) * .10f).roundToInt())
        val horizontal = (2 * unit).roundToInt()
        val vertical = (6 * unit).roundToInt()
        val highlight = InsetDrawable(Appearance.background(tint, 8 * unit), horizontal, vertical, horizontal, vertical)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), highlight)
            addState(intArrayOf(android.R.attr.state_selected), highlight.constantState?.newDrawable() ?: highlight)
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
    }
}
