// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.res.Resources
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import com.product.ui.ProductTokens
import kotlin.math.abs
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.KeyboardSurface

internal fun keyboardStripHeight(resources: Resources): Int =
    (ProductTokens.Size.Row.value * resources.displayMetrics.density).roundToInt()

/** The strip and keys share a pointer stream. The strip can contain IME
 * actions or the exercise phrase. Coordinates are always relative to the keys. */
internal open class KeyboardSwipePanel(
    context: Context,
    private val covered: () -> Boolean = { false },
    private val systemBottom: () -> Int = { 0 },
) : LinearLayout(context) {
    private lateinit var strip: View
    private lateinit var surface: KeyboardSurface
    private val header get() = strip as? KeyboardHeader
    private val slop get() = header?.touchSlop?.toFloat() ?: surface.touchSlop

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    fun attachKeys(row: View, keys: KeyboardSurface) {
        check(row.parent === this && !::surface.isInitialized)
        strip = row
        surface = keys
        // The game records a single, evenly spaced row of letter centres per line.
        // Never label a pair of separated halves as that continuous training grid.
        keys.supportsSplit = row is KeyboardHeader
        keys.overlayHost = this
        addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // The view below the keycaps belongs to the IME until the system navigation inset.
        var lowerTouch = false
        setOnTouchListener { view, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                lowerTouch = surface.acceptsWordSwipes && event.y >= surface.bottom && event.y < view.height - systemBottom()
            }
            if (!lowerTouch) return@setOnTouchListener false
            val forwarded = android.view.MotionEvent.obtain(event)
            try {
                forwarded.offsetLocation(-surface.left.toFloat(), -surface.top.toFloat())
                surface.dispatchTouchEvent(forwarded)
            } finally {
                forwarded.recycle()
                if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                    lowerTouch = false
                }
            }
        }
    }

    protected open fun enteredFromStrip() = Unit

    private fun acceptsEntry(event: MotionEvent): Boolean {
        val x = event.x - strip.left
        val y = event.y - strip.top
        return header?.acceptsSwipeOrigin(x, y)
            ?: (x >= 0 && x < strip.width && y >= 0 && y < strip.height)
    }

    private var headerTouch = false
    private var headerSwipe = false
    private var headerDragged = false
    private var headerScrollStart = 0
    private var headerStartX = 0f
    private var headerStartY = 0f
    private val suggestionBounds = Rect()

    private fun sendToSurface(event: MotionEvent) {
        val local = MotionEvent.obtain(event)
        try {
            local.offsetLocation(-surface.left.toFloat(), -surface.top.toFloat())
            if (local.actionMasked == MotionEvent.ACTION_UP &&
                (surface.isShortHeaderEntry(local.x, local.y) ||
                    (headerStartY < surface.top - slop && surface.isStraightPullPastLetters(local.x, local.y)))
            ) local.action = MotionEvent.ACTION_CANCEL
            surface.dispatchTouchEvent(local)
        } finally {
            local.recycle()
        }
    }

    private fun cancelHeaderTouch(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    private fun movedFromHeader(x: Float, y: Float) =
        KeyboardTouchPolicy.leftTapArea((x - headerStartX).toDouble(), (y - headerStartY).toDouble(), slop)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!::surface.isInitialized) return super.dispatchTouchEvent(event)
        val header = header
        val action = event.actionMasked
        if (surface.keyMenu != null) return super.dispatchTouchEvent(event)
        if (header != null && header.suggestions.routeRemovalTouch(event) { cancelHeaderTouch(event) }) {
            headerTouch = false
            return true
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) header?.foldingFromBird = false
        if (action == MotionEvent.ACTION_DOWN ||
            (action == MotionEvent.ACTION_POINTER_DOWN && !headerTouch && !headerSwipe && surface.typingPointer != -1)
        ) {
            val index = event.actionIndex
            val y = event.getY(index)
            if (y < surface.top && surface.extendsIntoHeader(event.getX(index) - surface.left, surface.top - y) &&
                strip.isShown && !covered() && (header == null ||
                    !header.active && !header.heldRecording && !header.floating &&
                    !header.overInlineAutofill(event.getX(index) - header.left, y - header.top))
            ) {
                headerTouch = false
                headerSwipe = false
                val redirected = event.withNewFingerAt(surface.top.toFloat())
                return try { super.dispatchTouchEvent(redirected) } finally { redirected.recycle() }
            }
            if (header != null && action == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2 &&
                y < surface.top && header.candidateScroll.isShown && !header.active &&
                !header.heldRecording && !header.floating && !covered()) {
                val x = event.getX(index)
                header.candidateScroll.getDrawingRect(suggestionBounds)
                offsetDescendantRectToMyCoords(header.candidateScroll, suggestionBounds)
                if (suggestionBounds.contains(x.toInt(), y.toInt()) &&
                    header.suggestions.wordAt(x - suggestionBounds.left) &&
                    !header.overInlineAutofill(x - header.left, y - header.top)) {
                    surface.finishLetterBeforePick(event)
                }
            }
        }
        if (action == MotionEvent.ACTION_DOWN) {
            headerSwipe = false
            headerDragged = false
            headerTouch = !covered() && surface.acceptsWordSwipes &&
                acceptsEntry(event)
            if (headerTouch) {
                headerScrollStart = header?.candidateScroll?.scrollX ?: 0
                headerStartX = event.x
                headerStartY = event.y
            }
        }
        val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (headerSwipe) {
            if (ended) headerSwipe = false
            sendToSurface(event)
            return true
        }
        if (!headerTouch) return super.dispatchTouchEvent(event)
        val scrolling = header != null && header.candidateScroll.scrollX != headerScrollStart &&
            abs(event.x - headerStartX) > 1.5f * abs(event.y - headerStartY)
        if (action == MotionEvent.ACTION_CANCEL || event.pointerCount != 1 ||
            header?.active == true || header?.heldRecording == true || covered() ||
            scrolling
        ) {
            headerTouch = false
            return super.dispatchTouchEvent(event)
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (surface.beginHeaderSwipe(event, surface.left, surface.top)) {
                cancelHeaderTouch(event)
                headerTouch = false
                headerSwipe = true
                enteredFromStrip()
                return true
            }
            headerDragged = headerDragged || movedFromHeader(event.x, event.y) ||
                (0 until event.historySize).any { movedFromHeader(event.getHistoricalX(it), event.getHistoricalY(it)) }
        }
        if (action == MotionEvent.ACTION_UP) {
            headerTouch = false
            if (headerDragged || movedFromHeader(event.x, event.y)) {
                // A drag that stayed in the strip is not a tap on a suggestion.
                cancelHeaderTouch(event)
                return true
            }
        }
        return super.dispatchTouchEvent(event) || headerTouch
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        val header = if (::strip.isInitialized) header else null
        header?.drawFloatingDockPreview(canvas)
        super.dispatchDraw(canvas)
        if (!::surface.isInitialized || covered()) return
        canvas.save()
        canvas.translate(surface.left.toFloat(), surface.top.toFloat())
        val fading = surface.drawTrail(canvas, (strip.top - surface.top).toFloat())
        val candidates = if (header != null && surface.releasedPreview != null && header.candidateScroll.isShown) {
            header.candidateScroll.getDrawingRect(suggestionBounds)
            offsetDescendantRectToMyCoords(header.candidateScroll, suggestionBounds)
            suggestionBounds.offset(-surface.left, -surface.top)
            suggestionBounds
        } else null
        surface.drawKeyPreview(canvas, -surface.top.toFloat(), candidates,
            header?.windows?.colors)
        canvas.restore()
        if (fading) postInvalidateOnAnimation()
    }
}
