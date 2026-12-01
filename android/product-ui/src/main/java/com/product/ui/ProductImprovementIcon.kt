package com.product.ui

import android.graphics.Color
import androidx.compose.ui.graphics.toArgb

/** Choose an icon ink that remains legible on a solid or two-tone panel. */
fun improvementIconInk(background: Int, gradientEnd: Int = background): Int {
    val start = Color.luminance(background)
    val end = Color.luminance(gradientEnd)
    fun contrast(ink: Int): Float {
        val light = Color.luminance(ink)
        fun ratio(surface: Float) = (maxOf(light, surface) + 0.05f) / (minOf(light, surface) + 0.05f)
        return minOf(ratio(start), ratio(end))
    }
    val dark = ProductTokens.Color.Success.toArgb()
    val light = ProductTokens.Color.SuccessDark.toArgb()
    val green = if (contrast(dark) >= contrast(light)) dark else light
    if (contrast(green) >= 3f) return green
    return if (contrast(Color.BLACK) >= contrast(Color.WHITE)) Color.BLACK else Color.WHITE
}
