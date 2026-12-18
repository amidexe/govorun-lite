// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import ru.govorun.keyboard.Palette

/** The scroll hint stays faint while earlier tools are off screen. It has no hit area. */
internal class KeyboardCommandStrip(context: Context) : HorizontalScrollView(context) {
    private val indicator = CommandScrollIndicator(resources.displayMetrics.density)
    private var strength = 0f
    private var resting = 0f
    private val fade = ValueAnimator.ofFloat(1f, 0f).apply {
        duration = ViewConfiguration.getScrollBarFadeDuration().toLong()
        addUpdateListener {
            strength = resting + (1f - resting) * (it.animatedValue as Float)
            invalidate()
        }
    }
    private val settle = Runnable {
        resting = CommandScrollIndicator.resting(scrollX != 0)
        fade.start()
    }

    fun tint(palette: Palette) {
        indicator.color = KeyboardOverlayStyle.resolve(context, palette).text
        invalidate()
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (x == oldX) return
        removeCallbacks(settle)
        fade.cancel()
        if (!isShown || !canScrollHorizontally(1) && !canScrollHorizontally(-1)) {
            strength = 0f
            return
        }
        strength = 1f
        postDelayed(settle, ViewConfiguration.getScrollDefaultDelay().toLong())
    }

    override fun onDrawForeground(canvas: Canvas) {
        super.onDrawForeground(canvas)
        if (strength == 0f) return
        indicator.draw(canvas, width, height, getChildAt(0)?.width ?: return, scrollX, strength, scrollX)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(settle)
        fade.cancel()
        strength = CommandScrollIndicator.resting(scrollX != 0)
        super.onDetachedFromWindow()
    }
}
