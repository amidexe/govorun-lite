// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import androidx.core.graphics.ColorUtils
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.Palette

/**
 * Keep the toolbar backdrop separate from actions. Contrast themes use the unmodified panel.
 * Single actions and previews use a capsule. Menus use a smaller radius. Clipboard cards keep their own key colors.
 */
internal class KeyboardOverlayStyle(
    val palette: Palette,
    val tint: Int = Color.TRANSPARENT,
    val gradientEnd: Int? = null,
) {
    val fill = if (palette.neutralOverlays) palette.background else palette.key
    val feedback get() = if (palette.neutralOverlays) ColorUtils.blendARGB(fill, palette.text, .14f) else palette.pressed
    val selection = if (palette.neutralOverlays) palette.text else palette.accent
    val onSelection = if (palette.neutralOverlays) fill else palette.onAccent
    val start = composite(palette.background)
    val end = gradientEnd?.let(::composite)
    val text = palette.text
    val outline = ColorUtils.setAlphaComponent(text, 46)
    val supportingText by lazy(LazyThreadSafetyMode.NONE) {
        palette.muted.takeIf { ColorUtils.calculateContrast(it, fill) >= 4.5 } ?: text
    }

    private fun composite(color: Int) =
        if (tint == Color.TRANSPARENT) color else ColorUtils.compositeColors(tint, color)

    private fun surface(density: Float, radius: Float, pressed: Boolean, selected: Boolean) =
        Appearance.background(if (pressed) feedback else fill, radius).apply {
            setStroke(outlineWidth(density), if (selected) text else outline)
        }

    fun background(density: Float, width: Int, height: Int, pressed: Boolean = false, sheet: Boolean = false) =
        surface(density, radius(density, width, height, sheet), pressed, false)

    // Android additionally clamps the radius to half the actual bounds of wrap-content views.
    fun sheet(density: Float, selected: Boolean = false) =
        surface(density, sheetRadius(density), false, selected)

    fun ripple(content: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(feedback), content, null)

    companion object {
        // A normal single row of alternatives is 44 dp high with 13 dp on each side.
        // A single action rounds to a semicircle. Multi-row lists use the shared card radius.
        const val ACTION_HEIGHT_DP = 36
        const val PANEL_ICON_DP = 22
        private const val MAX_RADIUS_DP = 35f

        private fun sheetRadius(density: Float) = ProductTokens.Radius.Lg.value * density

        fun radius(density: Float, width: Int, height: Int, sheet: Boolean = false): Float {
            val limit = if (sheet) sheetRadius(density) else MAX_RADIUS_DP * density
            return minOf(limit, minOf(width, height).coerceAtLeast(0) / 2f)
        }

        fun outlineWidth(density: Float) = (density * .75f).roundToInt().coerceAtLeast(1)

        fun resolve(context: Context, palette: Palette = Appearance.palette(context)) =
            KeyboardOverlayStyle(
                palette, keyboardToolbarTint(palette, Appearance.prefs(context).getBoolean("borders", true)),
                keyboardTheme(context)?.gradientEnd(palette.background),
            )
    }
}

/** Per-view cache for canvas overlays. Repainting or fading must not recreate gradients. */
internal class KeyboardOverlayBackground {
    private var style: KeyboardOverlayStyle? = null
    private var normal: GradientDrawable? = null
    private var pressed: GradientDrawable? = null
    private var scale = 0f

    fun draw(canvas: Canvas, colors: KeyboardOverlayStyle, density: Float, width: Int, height: Int,
             left: Float, top: Float, down: Boolean = false, opacity: Float = 1f) {
        if (style !== colors || scale != density) {
            style = colors
            scale = density
            normal = null
            pressed = null
        }
        val shape = if (down) {
            pressed ?: colors.background(density, width, height, pressed = true).also { pressed = it }
        } else {
            normal ?: colors.background(density, width, height).also { normal = it }
        }
        if (shape.bounds.width() != width || shape.bounds.height() != height) {
            shape.cornerRadius = KeyboardOverlayStyle.radius(density, width, height)
            shape.setBounds(0, 0, width, height)
        }
        shape.alpha = (opacity * 255).roundToInt().coerceIn(0, 255)
        val count = canvas.save()
        canvas.translate(left, top)
        shape.draw(canvas)
        canvas.restoreToCount(count)
    }
}
