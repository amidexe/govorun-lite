package com.govorun.lite.overlay

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun drawDrawable(
    canvas: Canvas,
    drawable: Drawable?,
    centerX: Float,
    centerY: Float,
    size: Int,
    tint: Int,
    alpha: Float = 1f,
    rotationDegrees: Float = 0f,
) {
    drawable ?: return
    drawable.setTint(tint)
    drawable.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
    val half = size / 2
    drawable.setBounds(
        centerX.toInt() - half,
        centerY.toInt() - half,
        centerX.toInt() + half,
        centerY.toInt() + half,
    )
    val saveCount = canvas.save()
    canvas.rotate(rotationDegrees, centerX, centerY)
    drawable.draw(canvas)
    canvas.restoreToCount(saveCount)
    drawable.alpha = 255
}

internal class BirdImprovementMarks(context: android.content.Context) {
    private val official = context.getDrawable(com.product.ui.R.drawable.ic_keyboard_text_official)?.mutate()
    private val own = context.getDrawable(com.product.ui.R.drawable.ic_keyboard_text_own)?.mutate()
    fun forServer(selfHosted: Boolean): Drawable? = if (selfHosted) own else official
}

/** Draw the badge portion of the edit vector at the same raster size as the toolbar action. */
internal fun drawImprovementMark(canvas: Canvas, badge: Drawable?, x: Float, y: Float, side: Int, tint: Int) {
    badge ?: return
    val saved = canvas.save()
    canvas.translate((x - side / 2f).toInt().toFloat(), (y - side / 2f).toInt().toFloat())
    canvas.clipRect(side * 16f / 24, 0f, side.toFloat(), side / 2f)
    badge.setBounds(0, 0, side, side)
    badge.setTint(tint)
    badge.draw(canvas)
    canvas.restoreToCount(saved)
}

internal inline fun withPaintAlpha(paint: Paint, alpha: Int, block: () -> Unit) {
    val previous = paint.alpha
    paint.alpha = alpha.coerceIn(0, 255)
    block()
    paint.alpha = previous
}

/** Three dots with a travelling wave; [chasing] strengthens the wave. */
internal fun drawActivityDots(
    canvas: Canvas,
    paint: Paint,
    centerX: Float,
    centerY: Float,
    reveal: Float,
    chasing: Boolean,
    tint: Int,
    phase: Float,
    spacing: Float,
    baseRadius: Float,
) {
    val alphaProgress = ((reveal - 0.28f) / 0.52f).coerceIn(0f, 1f)
    val start = centerX - spacing
    repeat(3) { index ->
        val wave = (sin(phase * 2f * PI.toFloat() - index * 0.9f) + 1f) / 2f
        paint.color = tint
        paint.alpha = (
            alphaProgress * if (chasing) 90 + wave * 165 else 145 + wave * 90
        ).toInt().coerceIn(0, 255)
        canvas.drawCircle(start + spacing * index, centerY, baseRadius * (0.82f + wave * 0.32f), paint)
    }
    paint.alpha = 255
}

internal fun drawRoundBirdBackground(
    canvas: Canvas,
    cx: Float,
    cy: Float,
    radius: Float,
    palette: BubblePalette,
    animations: BubbleAnimations,
    recording: Boolean,
    fill: Paint?,
) {
    if (!recording && animations.idleHaloActive && animations.idleHaloAlpha > 0f) {
        withPaintAlpha(palette.idleHaloPaint, (animations.idleHaloAlpha * 255f).toInt()) {
            canvas.drawCircle(cx, cy, animations.idleHaloRadius, palette.idleHaloPaint)
        }
    }
    if (recording && animations.recordingHaloRadius > 0f) {
        canvas.drawCircle(cx, cy, animations.recordingHaloRadius, palette.legacyRecordingHaloPaint)
    }
    if (fill != null) canvas.drawCircle(cx, cy, radius, fill)
}
