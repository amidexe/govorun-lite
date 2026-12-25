// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.animation.PathInterpolator
import kotlin.math.roundToInt

/** Lay out complete words once. Animate only the visible boundaries between them. */
internal class KeyboardCandidateFlowMotion(private val buttons: List<CandidateButton>) {
    private val start = FloatArray(MAX_KEYBOARD_SUGGESTIONS)
    private val current = FloatArray(MAX_KEYBOARD_SUGGESTIONS)
    private val clip = Rect()
    private var count = 0
    private var pending = false
    private val motion = lazy {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 140
            interpolator = PathInterpolator(0.2f, 0f, 0.2f, 1f)
            addUpdateListener { draw(it.animatedFraction) }
        }
    }

    fun prepare(oldCount: Int, newCount: Int) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            reset()
            return
        }
        // A fast key can arrive partway through a transition, even before layout.
        // Continue from the visible widths, never from the previous target widths.
        for (i in 0 until newCount) {
            start[i] = when {
                i >= oldCount -> 0f
                i < count -> current[i]
                else -> buttons[i].width.toFloat()
            }
        }
        reset()
        count = newCount
        start.copyInto(current, endIndex = count)
        pending = true
    }

    fun onLayout() {
        if (!pending) return
        pending = false
        if ((0 until count).none { start[it] != buttons[it].width.toFloat() }) {
            count = 0
            return
        }
        draw(0f)
        motion.value.start()
    }

    private fun draw(progress: Float) {
        var left = 0f
        for (i in 0 until count) {
            val button = buttons[i]
            val width = start[i] + (button.width - start[i]) * progress
            current[i] = width
            button.translationX = left - button.left
            button.clipBounds = if (width < button.width) {
                clip.set(0, 0, width.roundToInt(), button.height)
                clip
            } else null
            left += width
        }
        if (progress >= 1f) count = 0
    }

    fun reset() {
        if (count == 0) return
        pending = false
        if (motion.isInitialized()) motion.value.cancel()
        for (i in 0 until count) {
            buttons[i].translationX = 0f
            buttons[i].clipBounds = null
        }
        count = 0
    }
}
