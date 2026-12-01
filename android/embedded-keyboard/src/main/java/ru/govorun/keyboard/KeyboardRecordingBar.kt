// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import ru.govorun.keyboard.ui.KEYBOARD_HAZE_FRAME_DELAY_MS
import ru.govorun.keyboard.ui.KeyboardRecordingLight

/** Recording light and the short discard animation behind the header controls. */
class KeyboardRecordingBar(
    context: Context,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val animationEnded: () -> Unit = {},
) : View(context) {
    private val density = resources.displayMetrics.density
    private val light = KeyboardRecordingLight(::invalidate)
    private val nextLightFrame = Runnable { invalidate() }
    private val logo = requireNotNull(context.getDrawable(R.drawable.ic_govorun_bird)).mutate()
    private var origin = 0f
    private var originY = 0f
    private var target = 0f
    private data class Flight(val ink: Int, val startedAt: Long, val offset: Float, val destination: Float?)
    private var flight: Flight? = null
    private var birdOffset = 0f
    private var vertical = false
    val dropAnimating: Boolean get() = flight != null
    val improveAnimating: Boolean get() = flight?.destination != null
    val cancelAnimating: Boolean get() = dropAnimating && !improveAnimating

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun render(value: VoicePhase) {
        if (cancelAnimating && (value == VoicePhase.CONNECTING || value == VoicePhase.LISTENING)) flight = null
        invalidate()
    }

    fun setOrigin(birdCenter: Float, cancelCenter: Float, centerY: Float = height / 2f) { origin = birdCenter; target = cancelCenter; originY = centerY }
    internal fun setLight(visible: Boolean, style: KeyboardRecordingLight.Style, listening: Boolean = visible) =
        light.render(visible, style, clock(), listening)
    internal fun setLightBounds(
        top: Int, rowHeight: Int, radius: Float, extendHalo: Boolean = false, vertical: Boolean = false,
    ) {
        this.vertical = vertical
        light.layout((if (vertical) height else width).toFloat(), top.toFloat(), rowHeight.toFloat(), radius, extendHalo)
    }
    internal fun setSpeechActive(active: Boolean) = light.setSpeechActive(active, clock())
    internal fun setBirdOffset(offset: Float) {
        if (birdOffset == offset) return
        birdOffset = offset
        invalidate()
    }
    fun cancel(ink: Int) = startFlight(ink, null)

    internal fun improve(ink: Int, destination: Float) = startFlight(ink, destination)

    private fun startFlight(ink: Int, destination: Float?) {
        flight = Flight(ink, clock(), birdOffset, destination)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val saved = canvas.save()
        if (vertical) {
            canvas.translate(width.toFloat(), 0f)
            canvas.rotate(90f)
        }
        drawRecording(canvas)
        canvas.restoreToCount(saved)
    }

    private fun drawRecording(canvas: Canvas) {
        removeCallbacks(nextLightFrame)
        val current = flight
        if (current == null) {
            if (light.draw(canvas, origin + birdOffset, originY, clock()) && isAttachedToWindow && isShown) {
                postDelayed(nextLightFrame, KEYBOARD_HAZE_FRAME_DELAY_MS)
            }
            return
        }
        val progress = if (!ValueAnimator.areAnimatorsEnabled()) 1f else
            ((clock() - current.startedAt).toFloat() / RecordingMotion.CANCEL_ANIMATION_MS).coerceIn(0f, 1f)
        val startX = origin + current.offset
        val travel = (progress / .65f).coerceIn(0f, 1f)
        val destination = current.destination ?: target
        val x = startX + (destination - startX) * travel
        val y = originY - sin(PI * travel).toFloat() * 14f * density
        val scale = 1f - travel
        canvas.save()
        canvas.translate(x, y)
        val rotation = if (current.destination == null) -50f else 50f
        canvas.rotate(rotation * travel - (if (vertical) 90f else 0f))
        canvas.scale(scale, scale)
        logo.setTint(current.ink)
        logo.setBounds((-13.5f*density).toInt(), (-13.5f*density).toInt(), (13.5f*density).toInt(), (13.5f*density).toInt())
        logo.draw(canvas); canvas.restore()
        if (progress >= 1f) { flight = null; post { animationEnded() } }
        else if (isAttachedToWindow && isShown) postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextLightFrame)
        light.reset()
        flight = null
        super.onDetachedFromWindow()
    }
}
