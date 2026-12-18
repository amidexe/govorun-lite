// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.Canvas
import android.graphics.RenderNode
import android.graphics.Typeface
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.Palette

/** Reuse the unchanged keys between taps. The trail, preview and background
 * stay live. Geometry changes discard the recording in rebuildKeys(). */
internal class LetterKeyLayer {
    data class Style(
        val width: Int, val height: Int, val palette: Palette, val typeface: Typeface,
        val upper: Boolean, val caps: Boolean, val russian: Boolean, val borders: Boolean,
        val depth: Boolean, val digits: Boolean, val hints: Boolean,
        val emoji: Boolean, val enterIcon: Int?, val punctuation: String,
        val letterSize: Float, val digitSize: Float, val font: Float, val hint: Float,
        val radius: Float, val inset: Float, val digitInset: Float,
    )

    data class FontSpec(
        val typeface: Typeface, val upper: Boolean, val unit: Float, val compactRows: Boolean,
        val referenceHeight: Float?, val scale: Float, val letter: Float, val digit: Float,
    )
    data class Sizes(val letter: Float, val digit: Float)

    private var font: FontSpec? = null
    private var sizes: Sizes? = null
    private var style: Style? = null
    private val grid = RenderNode("Keyboard letters")

    // Key bounds and labels are fixed until rebuildKeys(). Presses do not change font metrics.
    inline fun measure(spec: FontSpec, fit: () -> Sizes): Sizes {
        if (font == spec) sizes?.let { return it }
        return fit().also { sizes = it; font = spec }
    }

    fun reset() {
        font = null
        sizes = null
        style = null
        grid.discardDisplayList()
    }

    fun draw(canvas: Canvas, next: Style, pressed: KeyArea?, background: Int?,
             paint: (Canvas, KeyArea?, Boolean) -> Unit) {
        if (style != next || !grid.hasDisplayList()) {
            grid.setPosition(0, 0, next.width, next.height)
            val recording = grid.beginRecording()
            try { paint(recording, null, false) } finally { grid.endRecording() }
            style = next
        }
        if (pressed == null) {
            canvas.drawRenderNode(grid)
            return
        }
        // Repaint just the cell. Keep the underlying gradient intact on transparent themes.
        if (background != null) {
            canvas.drawRenderNode(grid)
            val save = canvas.save()
            canvas.clipRect(pressed.rect)
            canvas.drawColor(background)
            canvas.restoreToCount(save)
        } else {
            val save = canvas.save()
            canvas.clipOutRect(pressed.rect)
            canvas.drawRenderNode(grid)
            canvas.restoreToCount(save)
        }
        paint(canvas, pressed, true)
    }
}
