package com.govorun.lite.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.core.content.ContextCompat
import com.govorun.lite.R
import kotlin.math.roundToInt

/** The keyboard microphone glyph. The recording bar draws the optional haze. */
internal class KeyboardBirdView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val toolbarSize = (com.product.ui.ProductTokens.Size.KeyboardToolbarIcon.value * density).roundToInt()
    private val glyphUnit = toolbarSize / 24f
    // The shallow bird silhouette needs slightly more space than the square toolbar glyphs.
    private val iconSize = 25.5f * glyphUnit
    private val bird = ContextCompat.getDrawable(context, R.drawable.ic_bird_24)?.mutate()
    private val marks = BirdImprovementMarks(context)
    private var selfHosted = false
    private var automatic = false
    var displayedInk = Color.GRAY
        private set
    private val failure = BubbleFallbackSignal({ invalidate() }, {})
    private var failed = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun render(foreground: Int, failed: Boolean, automatic: Boolean = false, selfHosted: Boolean = false) {
        this.selfHosted = selfHosted
        this.automatic = automatic
        if (failed && !this.failed && ValueAnimator.areAnimatorsEnabled()) failure.show()
        if (!failed && failure.isVisible()) failure.cancel()
        this.failed = failed
        displayedInk = foreground
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val x = width / 2f + failure.offsetX(3 * density)
        val y = height / 2f
        drawDrawable(canvas, bird, x - 2.5f * glyphUnit, y + 1.5f * glyphUnit, iconSize.roundToInt(), displayedInk)
        if (automatic) {
            val badgeOffset = if (selfHosted) 5f else 2.4f
            drawImprovementMark(canvas, marks.forServer(selfHosted), x + badgeOffset * glyphUnit, y, toolbarSize, displayedInk)
        }
    }

    override fun onDetachedFromWindow() {
        failure.cancel()
        super.onDetachedFromWindow()
    }
}
