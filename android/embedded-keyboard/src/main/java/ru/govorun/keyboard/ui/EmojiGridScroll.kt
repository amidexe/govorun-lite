// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyboardSurface

internal class EmojiGridScroll(private val surface: KeyboardSurface) : Runnable {
    private val config = ViewConfiguration.get(surface.context)
    private val scroller = OverScroller(surface.context)
    private var velocity: VelocityTracker? = null
    private var lastY = 0

    fun begin(event: MotionEvent) {
        cancel()
        if (!surface.emojiSearching && surface.emojiPanel.inGrid(event.x, event.y)) {
            velocity = VelocityTracker.obtain().also { it.addMovement(event) }
        }
    }

    fun sample(event: MotionEvent) {
        velocity?.addMovement(event)
    }

    fun release(event: MotionEvent, scrolling: Boolean) {
        val tracker = velocity ?: return
        velocity = null
        val speed = if (scrolling) {
            tracker.addMovement(event)
            tracker.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
            -tracker.yVelocity.roundToInt()
        } else 0
        tracker.recycle()
        if (abs(speed) < config.scaledMinimumFlingVelocity) return
        val panel = surface.emojiPanel
        val limit = panel.gridLimit.roundToInt()
        if (limit == 0) return
        lastY = panel.gridOffset.roundToInt()
        scroller.fling(0, lastY, 0, speed, 0, 0, 0, limit)
        surface.postOnAnimation(this)
    }

    override fun run() {
        if (!surface.emoji || surface.emojiSearching || !scroller.computeScrollOffset()) return
        val y = scroller.currY
        if (surface.emojiPanel.scrollGrid((y - lastY).toFloat())) surface.rebuildKeys()
        lastY = y
        if (!scroller.isFinished) surface.postOnAnimation(this)
    }

    fun cancel() {
        surface.removeCallbacks(this)
        scroller.forceFinished(true)
        velocity?.recycle()
        velocity = null
    }
}
