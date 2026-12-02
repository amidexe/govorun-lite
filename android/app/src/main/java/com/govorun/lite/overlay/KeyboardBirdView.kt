package com.govorun.lite.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.govorun.lite.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** The keyboard microphone glyph. The recording bar draws the optional haze. */
internal class KeyboardBirdView(
    context: Context,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val toolbarSize = (com.product.ui.ProductTokens.Size.KeyboardToolbarIcon.value * density).roundToInt()
    private val glyphUnit = toolbarSize / 24f
    // The shallow bird silhouette needs slightly more space than the square toolbar glyphs.
    private val iconSize = 25.5f * glyphUnit
    private val bird = ContextCompat.getDrawable(context, R.drawable.ic_bird_24)?.mutate()
    private val marks = BirdImprovementMarks(context)
    private var selfHosted = false
    private var automatic = false
    private val red = requireNotNull(BirdColors.preset(BirdColors.RED)).seed
    private var idleInk = Color.GRAY
    private var renderedBackground: Int? = null
    private var themed = false
    private var recordingColor = Color.GRAY
    val displayedInk get() = if (recording && !themed) recordingColor else idleInk
    private var recording = false
    private var breathing = false
    private var started = 0L
    private val failure = BubbleFallbackSignal({ invalidate() }, {})
    private var failed = false
    private val nextPulseFrame = Runnable { invalidate() }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun render(foreground: Int, background: Int, active: Boolean, listen: Boolean, failed: Boolean,
        themedRecordingInk: Int?, automatic: Boolean = false, selfHosted: Boolean = false) {
        this.selfHosted = selfHosted
        this.automatic = automatic
        if (failed && !this.failed && ValueAnimator.areAnimatorsEnabled()) failure.show()
        if (!failed && failure.isVisible()) failure.cancel()
        this.failed = failed
        idleInk = foreground
        themed = themedRecordingInk != null
        if (!themed && renderedBackground != background) {
            renderedBackground = background
            val endpoint = if (ColorUtils.calculateContrast(Color.WHITE, background) > ColorUtils.calculateContrast(Color.BLACK, background)) Color.WHITE else Color.BLACK
            recordingColor = (0..10).asSequence().map { ColorUtils.blendARGB(red, endpoint, it / 10f) }
                .first { ColorUtils.calculateContrast(it, background) >= 4.5 }
        }
        val nextBreathing = active && listen
        if (nextBreathing && !breathing) started = clock()
        breathing = nextBreathing
        recording = active
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        removeCallbacks(nextPulseFrame)
        val now = clock()
        val animate = breathing && ValueAnimator.areAnimatorsEnabled()
        val period = if (themed) 2_900L else 2_400L
        val pulse = if (animate) ((1 - cos((now - started) % period * 2 * PI / period)) / 2).toFloat() else 0f
        val scale = if (recording && !themed) 1.10f + .06f * pulse else 1f + .10f * pulse
        val x = width / 2f + failure.offsetX(3 * density)
        val size = (iconSize * scale).roundToInt()
        val y = height / 2f
        // Grow toward the tail so the pulsing beak keeps its clearance from the badge.
        val growthOffset = size / 2 - iconSize.roundToInt() / 2
        drawDrawable(canvas, bird, x - 2.5f * glyphUnit - growthOffset, y + 1.5f * glyphUnit, size, displayedInk)
        if (automatic) {
            // The ghost has a flat lower edge. Clear the beak at the peak of its recording pulse.
            val badgeOffset = if (selfHosted) 5f else 2.4f
            drawImprovementMark(canvas, marks.forServer(selfHosted), x + badgeOffset * glyphUnit, y, toolbarSize, displayedInk)
        }
        if (animate && isAttachedToWindow && isShown) postDelayed(nextPulseFrame, 32)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextPulseFrame)
        failure.cancel()
        super.onDetachedFromWindow()
    }
}
