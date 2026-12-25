// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import kotlin.math.ceil
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R
import ru.govorun.keyboard.performKeyboardHaptic

internal const val MAX_KEYBOARD_SUGGESTIONS = 8

/** Rebind a bounded pool with stable leading slots and room to scroll for longer words. */
internal class KeyboardCandidateRow(private val context: Context, private val strip: LinearLayout,
    private val choose: (String) -> Unit, private val forget: (String) -> Unit) {
    private data class State(val words: List<String>, val alternate: String?, val gestureAlternatives: List<String>, val recommendation: String?,
        val rowLiteral: String?, val mode: Int, val palette: Palette, val face: Typeface, val scale: Float, val unit: Float,
        val dynamic: Boolean)
    private data class Item(val label: String, val suggestion: Boolean = false, val recommended: Boolean = false,
        val hold: (() -> Unit)? = null, val offersAlternatives: Boolean = false, val icon: Int? = null,
        val description: String? = null, val action: () -> Unit)
    private var state: State? = null
    var interactionsEnabled = true
    private var edit = 0L
    private val tap = CandidateTap()
    private val tapSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    fun invalidateOffer() {
        edit++
        interactionsEnabled = false
        tap.cancel()
    }

    private fun wordIndex(x: Float): Int {
        val contentX = x + viewport.scrollX - strip.left
        return items.indices.firstOrNull { index ->
            val button = pool[index]
            if (button.visibility != View.VISIBLE || !items[index].suggestion) return@firstOrNull false
            // A widening cell may still be clipped while its neighbour is already under the finger.
            val clip = button.clipBounds
            wordHit(contentX - button.x, button.width, clip?.left ?: 0, clip?.right ?: button.width)
        } ?: -1
    }

    fun wordAt(x: Float) = wordIndex(x) >= 0
    private var items = emptyList<Item>()
    private val emptySlot = Item("", suggestion = true, action = {})
    private enum class RowLayout { FIXED, FLOW, STANDARD }
    private var layout = RowLayout.STANDARD
    private val centeredRow get() = layout == RowLayout.FIXED
    var dynamic = KeyboardPreferences.dynamicSuggestions(Appearance.prefs(context))
    private val pool = ArrayList<CandidateButton>(MAX_KEYBOARD_SUGGESTIONS)
    private val flowMotion = KeyboardCandidateFlowMotion(pool)
    private val styles = ArrayList<CandidateButtonStyle?>(MAX_KEYBOARD_SUGGESTIONS)
    private val labelMeasure = android.text.TextPaint()
    private var measuredViewportWidth = -1
    private data class Removal(val item: Item, val button: CandidateButton, val popup: KeyboardDeletePopup)
    private var removal: Removal? = null
    private var ownsRemovalTouch = false
    private var cancelPressedButton = false
    private val removalLocation = IntArray(2)
    private val viewport = object : HorizontalScrollView(context) {
        private var touching = false
        private var ownsWordPress = false
        private var gliding = false
        private var home = 0
        private val finishGlide = Runnable { gliding = false }
        val browsing: Boolean get() = touching || gliding
        val hasTouch: Boolean get() = touching

        override fun shouldDelayChildPressedState(): Boolean = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val action = event.actionMasked
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    tap.cancel()
                    val index = wordIndex(event.x)
                    touching = true
                    ownsWordPress = index >= 0
                    val wasGliding = gliding
                    gliding = false
                    removeCallbacks(finishGlide)
                    if (ownsWordPress && !wasGliding) {
                        tap.begin(edit, event.x, event.y, pool[index].drawnText,
                            interactionsEnabled, items[index].label)
                        if (tap.active) performKeyboardHaptic()
                    }
                }
                MotionEvent.ACTION_MOVE -> if (tap.active) {
                    for (i in 0 until event.historySize) {
                        tap.move(event.getHistoricalX(i), event.getHistoricalY(i), tapSlop)
                    }
                    tap.move(event.x, event.y, tapSlop)
                }
                MotionEvent.ACTION_CANCEL -> {
                    tap.cancel()
                    ownsWordPress = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> tap.cancel()
                MotionEvent.ACTION_UP -> if (ownsWordPress) {
                    ownsWordPress = false
                    tap.move(event.x, event.y, tapSlop)
                    val index = tap.resolve(wordIndex(event.x)) { pressed ->
                        items.indexOfFirst { it.suggestion && it.label == pressed }
                    }
                    val button = pool.getOrNull(index)
                    val label = items.getOrNull(index)?.label
                    val pick = tap.release(edit, label, button?.drawnText, interactionsEnabled)
                    // Consume the native press synchronously, including any queued click.
                    // A pooled button may be rebound before View's posted click runs.
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                    touching = false
                    if (pick && button != null) button.performClick()
                    return true
                }
            }
            val handled = super.dispatchTouchEvent(event)
            if (!handled) {
                tap.cancel()
                ownsWordPress = false
            }
            if (!handled || event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                touching = false
            }
            return handled
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            val intercepted = super.onInterceptTouchEvent(event)
            if (intercepted) {
                // A scrolling gesture must still receive its UP to calculate fling velocity.
                tap.cancel()
                ownsWordPress = false
            }
            return intercepted
        }

        override fun fling(velocityX: Int) {
            gliding = velocityX != 0 && canScrollHorizontally(velocityX)
            if (gliding) extendGlide()
            super.fling(velocityX)
        }

        private fun extendGlide() {
            removeCallbacks(finishGlide)
            postOnAnimationDelayed(finishGlide, 64L)
        }

        override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
            super.onScrollChanged(left, top, oldLeft, oldTop)
            if (left != oldLeft) {
                tap.cancel()
                if (gliding) extendGlide()
            }
        }

        fun returnToStart() {
            val wasGliding = gliding
            gliding = false
            removeCallbacks(finishGlide)
            scrollTo(home, 0)
            if (wasGliding) super.fling(0)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measureCandidateWidths(MeasureSpec.getSize(widthMeasureSpec))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val anchored = !browsing && scrollX == home
            super.onLayout(changed, l, t, r, b)
            home = if (centeredRow && width > 0) {
                candidateHome(pool[1].left, pool[1].width, width, 0, 0)
                    .coerceAtMost((strip.width - width).coerceAtLeast(0))
            } else 0
            if (anchored) scrollTo(home, 0)
            if (changed || browsing || scrollX != 0) flowMotion.reset() else flowMotion.onLayout()
        }

        override fun onDetachedFromWindow() {
            tap.cancel()
            ownsWordPress = false
            flowMotion.reset()
            dismissRemoval()
            ownsRemovalTouch = false
            touching = false
            returnToStart()
            super.onDetachedFromWindow()
        }

        override fun dispatchDraw(canvas: Canvas) {
            val restore = canvas.save()
            canvas.clipRect(scrollX, scrollY, scrollX + width, scrollY + height)
            try { super.dispatchDraw(canvas) } finally { canvas.restoreToCount(restore) }
        }
    }.apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength((HEADER_SCROLL_FADE_DP * resources.displayMetrics.density).roundToInt())
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(strip, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }
    val scroll: HorizontalScrollView get() = viewport

    val view = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        addView(scroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }

    private fun naturalWidth(button: Button, width: Int): Int {
        val textWidth = ceil(Layout.getDesiredWidth(button.text, button.paint)).toInt()
        return (textWidth + button.compoundPaddingLeft + button.compoundPaddingRight)
            .coerceAtLeast(button.minWidth).coerceAtMost(width)
    }

    private fun measureCandidateWidths(width: Int): Boolean {
        if (measuredViewportWidth == width) return false
        measuredViewportWidth = width
        val suggestions = width > 0 && items.firstOrNull()?.suggestion == true
        var changed = false
        // More columns fit on wide keyboards without making the text smaller.
        val leadingSlots = if (suggestions && layout == RowLayout.STANDARD) {
            (width / (pool.first().textSize * 5)).toInt().coerceIn(3, MAX_KEYBOARD_SUGGESTIONS)
        } else 0
        val slots = if (suggestions && centeredRow) candidateSlots(width, 0, 0,
            maxOf(pool[0].minWidth, pool[2].minWidth)) else null
        if (slots != null) fitCandidateLabels(slots, pool, 0, 0, labelMeasure)
        for (index in items.indices) {
            val button = pool[index]
            val centeredWidth = slots?.getOrNull(index)
            val limit = centeredWidth ?: if (suggestions) Int.MAX_VALUE else width
            if (button.maxWidth != limit) button.maxWidth = limit
            val slotWidth = if (index < leadingSlots) {
                width * (index + 1) / leadingSlots - width * index / leadingSlots
            } else 0
            val cellWidth = centeredWidth ?: if (suggestions) {
                val minimum = if (centeredRow) width / 3 else slotWidth
                maxOf(minimum, naturalWidth(button, limit))
            } else WRAP_CONTENT
            if (button.layoutParams.width != cellWidth) {
                button.layoutParams.width = cellWidth
                changed = true
            }
        }
        if (changed) strip.forceLayout()
        return changed
    }

    init {
        repeat(3) { button(it) }
        view.visibility = View.INVISIBLE
    }
    val populated: Boolean get() = items.isNotEmpty()

    fun showsReplacement(word: String): Boolean {
        if (!interactionsEnabled || state?.recommendation != word) return false
        val index = items.indexOfFirst { it.recommended && it.label == word }
        if (index !in 0..2) return false
        val button = pool[index]
        val bounds = Rect()
        return button.drawnReplacement == word && button.isShown && button.alpha > 0f &&
            button.layout?.getEllipsisCount(0) == 0 && button.getLocalVisibleRect(bounds) &&
            bounds.width() == button.width && bounds.height() == button.height
    }

    fun render(words: List<String>, alternate: String?, gestureAlternatives: List<String>, recommendation: String?,
        hidden: Boolean, palette: Palette, unit: Float, rowLiteral: String?) {
        val mode = if (!hidden && words.isNotEmpty()) 1 else 0
        val next = State(if (mode == 1) words.take(MAX_KEYBOARD_SUGGESTIONS) else emptyList(), alternate, gestureAlternatives, recommendation,
            rowLiteral, mode, palette, KeyboardTypography.interfaceTypeface(context),
            context.resources.configuration.fontScale, unit, dynamic)
        if (next == state) return
        dismissRemoval()
        state = next
        when (mode) {
            1 -> showWords()
            else -> display(emptyList())
        }
    }

    private fun showWords() {
        val current = requireNotNull(state)
        val candidates = current.words.mapIndexed { index, word -> wordItem(word, showAlternatives = index == 0) }
        if (candidates.isEmpty() || current.gestureAlternatives.isNotEmpty() || current.alternate != null) {
            display(candidates)
            return
        }
        if (current.dynamic) {
            display(candidates, RowLayout.FLOW)
            return
        }
        if (candidates.take(3).any { it.label.any(Char::isWhitespace) }) {
            display(candidates)
            return
        }
        val hasLiteral = current.rowLiteral == candidates.first().label
        val left = candidates.getOrNull(if (hasLiteral) 0 else 1) ?: emptySlot
        val first = candidates.getOrNull(if (hasLiteral) 1 else 0) ?: emptySlot
        val right = candidates.getOrNull(2) ?: emptySlot
        display(listOf(left, first, right) + candidates.drop(3), RowLayout.FIXED)
    }

    private fun wordItem(word: String, showAlternatives: Boolean = false): Item {
        val current = requireNotNull(state)
        val alternatives = showAlternatives && (current.alternate != null || current.gestureAlternatives.isNotEmpty())
        return Item(word, suggestion = true, recommended = word == current.recommendation, offersAlternatives = alternatives,
            hold = { showWordActions(word, alternatives) }, action = { choose(word) })
    }

    private fun beginRemoval(item: Item, button: CandidateButton): Boolean {
        val popup = KeyboardDeletePopup(button, context.getString(R.string.keyboard_remove_suggestion)) {
            if (interactionsEnabled && items.any { it === item }) forget(item.label)
        }
        if (!popup.show(RectF(0f, 0f, button.width.toFloat(), button.height.toFloat()))) return false
        removal = Removal(item, button, popup)
        ownsRemovalTouch = true
        cancelPressedButton = true
        button.isSelected = true
        return true
    }

    private fun dismissRemoval() {
        removal?.let {
            it.popup.dismiss()
            it.button.isSelected = false
        }
        removal = null
    }

    fun routeRemovalTouch(event: MotionEvent, cancelPress: () -> Unit): Boolean {
        if (!ownsRemovalTouch) return false
        if (cancelPressedButton) {
            cancelPressedButton = false
            cancelPress()
        }
        if (!interactionsEnabled || event.pointerCount != 1) dismissRemoval()
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> removal?.popup?.moveOnScreen(event.rawX, event.rawY)
            MotionEvent.ACTION_UP -> {
                val dragged = removal
                val dropped = dragged?.popup?.finishOnScreen(event.rawX, event.rawY) == true
                dismissRemoval()
                ownsRemovalTouch = false
                if (!dropped && dragged != null && dragged.item.offersAlternatives &&
                    items.any { it === dragged.item }) {
                    dragged.button.getLocationOnScreen(removalLocation)
                    val x = event.rawX - removalLocation[0]
                    val y = event.rawY - removalLocation[1]
                    if (x >= 0 && x < dragged.button.width && y >= 0 && y < dragged.button.height) {
                        dragged.item.hold?.invoke()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_DOWN -> {
                dismissRemoval()
                ownsRemovalTouch = false
            }
        }
        return event.actionMasked != MotionEvent.ACTION_DOWN
    }

    private fun showWordActions(word: String, showAlternatives: Boolean) {
        val current = requireNotNull(state)
        val actions = buildList {
            add(Item("", icon = R.drawable.ic_clipboard_back,
                description = context.getString(R.string.keyboard_suggestion_actions_back), action = ::showWords))
            add(Item(context.getString(R.string.keyboard_hide_action),
                description = context.getString(R.string.keyboard_hide_suggestion, word), action = { forget(word) }))
            if (showAlternatives) {
                (listOfNotNull(current.alternate) + current.gestureAlternatives).distinct()
                    .filterNot { it.equals(word, ignoreCase = true) }.forEach { add(wordItem(it)) }
            }
        }
        display(actions)
    }

    private fun button(index: Int): CandidateButton {
        while (pool.size <= index) {
            val position = pool.size
            val button = CandidateButton(context).apply {
                isAllCaps = false; maxLines = 1; minWidth = 0; minimumWidth = 0
                letterSpacing = 0f; gravity = Gravity.CENTER; includeFontPadding = false
                setOnClickListener { if (interactionsEnabled) items.getOrNull(position)?.action?.invoke() }
                setOnLongClickListener {
                    tap.cancel()
                    val item = items.getOrNull(position)
                    if (!interactionsEnabled || item?.hold == null) false
                    else if (viewport.hasTouch && beginRemoval(item, this)) true
                    else { item.hold.invoke(); true }
                }
            }
            pool.add(button); styles.add(null)
            strip.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        }
        return pool[index]
    }

    private fun display(entries: List<Item>, nextLayout: RowLayout = RowLayout.STANDARD) {
        val current = requireNotNull(state)
        val layoutChanged = layout != nextLayout
        val moved = layoutChanged || items.size != entries.size || items.indices.any { items[it].label != entries[it].label }
        val oldLeader = items.getOrNull(if (centeredRow) 1 else 0)?.label
        val continuingSuggestions = items.firstOrNull()?.suggestion == true && entries.firstOrNull()?.suggestion == true
        if (!layoutChanged && layout == RowLayout.FLOW && current.recommendation == null &&
            !viewport.browsing && scroll.scrollX == 0 && strip.isShown && strip.isLaidOut) {
            if (moved) flowMotion.prepare(items.size, entries.size)
        } else flowMotion.reset()
        layout = nextLayout
        if (moved) {
            measuredViewportWidth = -1
        }
        if (entries.isNotEmpty()) button(entries.lastIndex)
        pool.forEachIndexed { index, button ->
            val before = items.getOrNull(index); val after = entries.getOrNull(index)
            if (before?.label != after?.label || before?.description != after?.description || before?.suggestion != after?.suggestion) {
                button.cancelPendingInputEvents(); button.isPressed = false
            }
            if (before != null && after == null) button.text = ""
            button.visibility = when (after) {
                null -> View.GONE
                emptySlot -> View.INVISIBLE
                else -> View.VISIBLE
            }
        }
        items = entries
        entries.forEachIndexed { index, item ->
            val button = pool[index]
            if (!TextUtils.equals(button.text, item.label)) button.text = item.label
            button.replacement = item.label.takeIf { item.recommended }
            button.isLongClickable = item.hold != null
            if (button.contentDescription != item.description) button.contentDescription = item.description
            val style = CandidateButtonStyle(item.suggestion, item.recommended, item.icon, current.palette, current.face,
                current.scale, current.unit, centeredRow && index < 3)
            if (styles[index] != style) {
                measuredViewportWidth = -1
                styles[index] = style
                style.applyTo(button)
            }
        }
        if (moved) {
            val sameLeader = continuingSuggestions && oldLeader == entries.getOrNull(if (centeredRow) 1 else 0)?.label
            if (layoutChanged || !continuingSuggestions || !viewport.browsing && !sameLeader) viewport.returnToStart()
        }
        if (measuredViewportWidth < 0 && (scroll.width <= 0 || measureCandidateWidths(scroll.width))) scroll.requestLayout()
    }
}
