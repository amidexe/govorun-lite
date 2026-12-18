// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.view.ViewConfiguration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.Palette

/** Pixel-aligned scroll indicator shared by the keyboard and its preview. */
internal class CommandScrollIndicator(density: Float) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = (1.5f * density).roundToInt().coerceAtLeast(2).toFloat()
    private val iconSize = (ProductTokens.Size.KeyboardToolbarIcon.value * density).roundToInt()
    var color = 0

    fun draw(canvas: Canvas, width: Int, height: Int, content: Int, offset: Int, strength: Float, origin: Int = 0) {
        if (strength <= 0f || content <= width || width <= 0) return
        val start = origin.toFloat()
        // Leave half the space below the centered icon clear of the keys or preview border.
        val bottomInset = ((height - iconSize).coerceAtLeast(0) / 4f).roundToInt()
        val top = height - bottomInset - stroke
        val radius = stroke / 2f
        val scale = width.toFloat() / content
        val left = start + offset * scale
        ink.color = color
        ink.alpha = (46 * strength).roundToInt()
        canvas.drawRoundRect(start, top, start + width, top + stroke, radius, radius, ink)
        ink.alpha = (150 * strength).roundToInt()
        canvas.drawRoundRect(left, top, left + width * scale, top + stroke, radius, radius, ink)
    }

    companion object {
        fun resting(scrolled: Boolean) = if (scrolled) .7f else 0f
    }
}

@Composable
internal fun Modifier.commandScrollHint(scroll: ScrollState, palette: Palette): Modifier {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val indicator = remember(context, density, palette) {
        CommandScrollIndicator(density).apply { color = KeyboardOverlayStyle.resolve(context, palette).text }
    }
    val moving = scroll.isScrollInProgress
    val strength = animateFloatAsState(
        targetValue = if (moving) 1f else CommandScrollIndicator.resting(scroll.canScrollBackward),
        animationSpec = if (moving) tween(0) else tween(
            durationMillis = ViewConfiguration.getScrollBarFadeDuration(),
            delayMillis = ViewConfiguration.getScrollDefaultDelay(),
        ),
        label = "Toolbar scroll hint",
    )
    return drawWithContent {
        drawContent()
        val range = scroll.maxValue
        if (range > 0 && range != Int.MAX_VALUE) {
            val width = size.width.roundToInt()
            val offset = if (rtl) range - scroll.value else scroll.value
            indicator.draw(drawContext.canvas.nativeCanvas, width, size.height.roundToInt(), width + range, offset, strength.value)
        }
    }
}
