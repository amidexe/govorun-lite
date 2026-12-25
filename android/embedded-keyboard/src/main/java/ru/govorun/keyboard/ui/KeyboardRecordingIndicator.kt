// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.product.ui.ProductTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import ru.govorun.keyboard.VoicePhase

internal class KeyboardRecordingIndicator(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconSize = (ProductTokens.Size.KeyboardToolbarIcon.value * density).roundToInt().toFloat()
    private var phase: VoicePhase? = null
    private var phaseStart = 0L
    private var from = 0f
    private var target = 0f
    private var changedAt = 0L
    var ink = Color.BLACK
    var underBird = false
        private set

    fun show(phase: VoicePhase?, now: Long, underBird: Boolean = false): Boolean {
        val placementChanged = this.underBird != underBird
        this.underBird = underBird
        if (this.phase == phase) return placementChanged
        this.phase = phase
        phaseStart = now
        from = 0f
        target = 0f
        changedAt = now
        return true
    }

    fun level(value: Float, now: Long): Boolean {
        if (phase != VoicePhase.LISTENING || !value.isFinite()) return false
        val next = value.coerceIn(0f, 1f)
        if (next == target) return false
        from = levelAt(now)
        target = next
        changedAt = now
        return true
    }

    private val transitionMs get() = if (target > from) 72f else 155f

    private fun levelAt(now: Long): Float {
        val progress = ((now - changedAt) / transitionMs).coerceIn(0f, 1f)
        return from + (target - from) * progress
    }

    /** Returns true while the indicator needs another frame. */
    fun draw(canvas: Canvas, x: Float, y: Float, now: Long): Boolean {
        val animate = ValueAnimator.areAnimatorsEnabled()
        paint.color = ink
        paint.style = Paint.Style.FILL
        when (phase) {
            VoicePhase.LISTENING -> {
                val level = if (animate) levelAt(now) else .28f
                if (underBird) {
                    drawCompactEqualizer(canvas, x, y, now, level, animate)
                    return animate
                }
                drawRecordingEqualizer(canvas, x, y, iconSize, level, paint)
                return animate && from != target && now - changedAt < transitionMs
            }
            VoicePhase.PROCESSING -> {
                val alpha = Color.alpha(ink)
                repeat(3) { index ->
                    val position = (now - phaseStart - 128 * index) * 2 * PI / 1_140
                    val pulse = if (animate) (cos(position) + 1) / 2 else .5
                    paint.alpha = (alpha * (.38 + .62 * pulse)).roundToInt()
                    canvas.drawCircle(x + (index - 1) * 7f * density, y, 1.5f * density, paint)
                }
                return animate
            }
            else -> return false
        }
    }

    private fun drawCompactEqualizer(canvas: Canvas, x: Float, y: Float, now: Long, level: Float, animate: Boolean) {
        val cycle = (now - phaseStart) * 2 * PI / 1_600
        val pulse = if (animate) ((1 - cos(cycle)) / 2).toFloat() else .5f
        drawCompactRecordingEqualizer(canvas, x, y, density, .20f * pulse + .80f * level, paint)
    }
}

private val equalizerWeights = floatArrayOf(.40f, .73f, 1f, .78f, .45f)

internal fun drawCompactRecordingEqualizer(
    canvas: Canvas, x: Float, y: Float, density: Float, strength: Float, paint: Paint,
) {
    val radius = .72f * density
    for (index in equalizerWeights.indices) {
        val step = index - 2
        val center = x + (step * 3.4f - 2.5f) * density
        val bottom = y + (16f - .6f * step * step) * density
        val height = (1.4f + 5f * strength * equalizerWeights[index]) * density
        canvas.drawRoundRect(center - radius, bottom - height, center + radius, bottom, radius, radius, paint)
    }
}

internal fun drawRecordingEqualizer(canvas: Canvas, x: Float, y: Float, iconSize: Float, level: Float, paint: Paint) {
    val unit = iconSize / 24f
    val radius = unit * .925f
    for (index in equalizerWeights.indices) {
        val center = x + (index - 2) * 9.5f * unit
        val halfHeight = (2.64f + 9.46f * level * equalizerWeights[index]) * unit
        canvas.drawRoundRect(center - radius, y - halfHeight, center + radius,
            y + halfHeight, radius, radius, paint)
    }
}
