// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

internal const val MAX_KEYBOARD_SUGGESTIONS = 8

private const val WORD_TRANSITION_MILLIS = 100L
private val WordTransitionEasing = PathInterpolator(0.2f, 0f, 0.2f, 1f)

/** Rebind a bounded pool; longer words take their own width and the strip scrolls. */
internal class KeyboardCandidateRow(private val context: Context, private val strip: LinearLayout,
    private val choose: (String) -> Unit, private val restore: () -> Unit, private val forget: (String) -> Unit,
    private val addDictionaryWord: () -> Unit) {
    private data class State(val words: List<String>, val alternate: String?, val gestureAlternatives: List<String>, val recommendation: String?,
        val dictionaryWord: String?, val showAddWord: Boolean, val mode: Int, val palette: Palette, val face: Typeface, val scale: Float, val unit: Float)
    private data class Item(val label: String, val suggestion: Boolean = false, val recommended: Boolean = false,
        val hold: (() -> Unit)? = null, val icon: Int? = null, val description: String? = null, val action: () -> Unit)
    private data class Style(val suggestion: Boolean, val recommended: Boolean, val icon: Int?, val palette: Palette,
        val face: Typeface, val scale: Float, val unit: Float)
    private var state: State? = null
    private var items = emptyList<Item>()
    private val pool = ArrayList<Button>(MAX_KEYBOARD_SUGGESTIONS)
    private val styles = ArrayList<Style?>(MAX_KEYBOARD_SUGGESTIONS)
    private var animateWordLayout = false
    private var previousViewportWidth = 0
    val scroll = object : HorizontalScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = MeasureSpec.getSize(widthMeasureSpec)
            fitFirstSuggestions(cap)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val viewportWidth = right - left
            if (previousViewportWidth != viewportWidth) {
                animateWordLayout = false
                pool.forEach(::stopWordMotion)
            }
            previousViewportWidth = viewportWidth
            super.onLayout(changed, left, top, right, bottom)
            animateWordLayout = false
        }

        override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
            super.onScrollChanged(left, top, oldLeft, oldTop)
            if (left != oldLeft) pool.forEach(::stopWordMotion)
        }

        override fun onDetachedFromWindow() {
            animateWordLayout = false
            pool.forEach(::stopWordMotion)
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
        setFadingEdgeLength((8 * resources.displayMetrics.density).roundToInt())
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(strip, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }

    private val addWordButton = ImageButton(context).apply {
        setImageResource(R.drawable.ic_keyboard_dictionary_add)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        visibility = View.GONE
        setOnClickListener { addDictionaryWord() }
    }

    val view = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        addView(scroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        addView(addWordButton, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }

    private fun naturalWidth(button: Button, width: Int): Int {
        val textWidth = ceil(Layout.getDesiredWidth(button.text, button.paint)).toInt()
        return (textWidth + button.compoundPaddingLeft + button.compoundPaddingRight)
            .coerceAtLeast(button.minWidth).coerceAtMost(width)
    }

    private fun fitFirstSuggestions(width: Int) {
        val widths = IntArray(items.size) { WRAP_CONTENT }
        var remaining = width
        var visibleCount = 0
        if (width > 0 && items.firstOrNull()?.suggestion == true) {
            for (index in items.indices) {
                val natural = naturalWidth(pool[index], width)
                if (natural > remaining) break
                widths[index] = natural
                remaining -= natural
                visibleCount++
            }
        }
        // Fill the first screen with whole words. The rest remain reachable by scrolling.
        for (index in items.indices) {
            val button = pool[index]
            if (button.maxWidth != width) button.maxWidth = width
            if (index < visibleCount) {
                val extra = remaining / (visibleCount - index)
                widths[index] += extra
                remaining -= extra
            }
            if (button.layoutParams.width != widths[index]) {
                button.layoutParams.width = widths[index]
                strip.forceLayout()
            }
        }
    }

    init {
        repeat(3) { button(it) }
        view.visibility = View.INVISIBLE
    }
    val populated: Boolean get() = items.isNotEmpty() || addWordButton.visibility == View.VISIBLE

    fun render(words: List<String>, alternate: String?, gestureAlternatives: List<String>, recommendation: String?, recovery: Boolean,
        hidden: Boolean, palette: Palette, unit: Float, dictionaryWord: String?, showAddWord: Boolean) {
        val mode = if (hidden) 0 else if (recovery) 2 else if (words.isNotEmpty() || showAddWord) 1 else 0
        val next = State(if (mode == 1) words.take(MAX_KEYBOARD_SUGGESTIONS) else emptyList(), alternate, gestureAlternatives, recommendation,
            dictionaryWord, showAddWord, mode, palette, KeyboardTypography.interfaceTypeface(context),
            context.resources.configuration.fontScale, unit)
        if (next == state) return
        state = next
        when (mode) {
            1 -> showWords()
            2 -> display(listOf(Item("Вернуть текст", action = restore)))
            else -> display(emptyList())
        }
    }

    private fun showWords() {
        val current = requireNotNull(state)
        val candidates = current.words.mapIndexed { index, word -> wordItem(word, showAlternatives = index == 0) }
        display(candidates, addWord = current.dictionaryWord?.takeIf { current.showAddWord })
    }

    private fun wordItem(word: String, showAlternatives: Boolean = false) =
        Item(word, suggestion = true, recommended = word == state?.recommendation,
            hold = { showWordActions(word, showAlternatives) }, action = { choose(word) })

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
        display(actions, addWord = current.dictionaryWord?.takeIf { it == word })
    }

    private fun stopWordMotion(button: Button) {
        if (button.translationX == 0f) return
        button.animate().cancel()
        button.translationX = 0f
    }

    private fun button(index: Int): Button {
        while (pool.size <= index) {
            val position = pool.size
            val button = Button(context).apply {
                isAllCaps = false; maxLines = 1; minWidth = 0; minimumWidth = 0
                letterSpacing = 0f; gravity = Gravity.CENTER; includeFontPadding = false
                setOnClickListener { items.getOrNull(position)?.action?.invoke() }
                setOnLongClickListener { items.getOrNull(position)?.hold?.let { it(); true } ?: false }
                addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    if (animateWordLayout && visibility == View.VISIBLE && oldRight > oldLeft &&
                        top == oldTop && bottom == oldBottom) {
                        val shift = (oldLeft + oldRight - left - right) / 2f
                        if (abs(shift) >= 1f) {
                            val limit = minOf(paddingLeft, paddingRight) * .75f
                            val offset = (translationX + shift).coerceIn(-limit, limit)
                            animate().cancel()
                            translationX = if (abs(offset) >= 1f) offset else 0f
                            if (translationX != 0f) animate().translationX(0f)
                                .setDuration(WORD_TRANSITION_MILLIS).setInterpolator(WordTransitionEasing).start()
                        }
                    }
                }
            }
            pool.add(button); styles.add(null)
            strip.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        }
        return pool[index]
    }

    private fun display(entries: List<Item>, addWord: String? = null) {
        val current = requireNotNull(state)
        updateAddWordButton(addWord, current)
        val moved = items.size != entries.size || items.indices.any { items[it].label != entries[it].label }
        if (moved) {
            // Measure once at the final size. A change of cell position only animates translation X.
            animateWordLayout = items.firstOrNull()?.suggestion == true && entries.firstOrNull()?.suggestion == true &&
                scroll.scrollX == 0 && strip.isShown && strip.isLaidOut && ValueAnimator.areAnimatorsEnabled()
            if (!animateWordLayout) pool.forEach(::stopWordMotion)
        }
        if (entries.isNotEmpty()) button(entries.lastIndex)
        pool.forEachIndexed { index, button ->
            val before = items.getOrNull(index); val after = entries.getOrNull(index)
            if (before?.label != after?.label || before?.description != after?.description || before?.suggestion != after?.suggestion) {
                button.cancelPendingInputEvents(); button.isPressed = false
            }
            if (before != null && after == null) {
                stopWordMotion(button)
                button.text = ""
            }
            button.visibility = if (after == null) View.GONE else View.VISIBLE
        }
        items = entries
        entries.forEachIndexed { index, item ->
            val button = pool[index]
            if (!TextUtils.equals(button.text, item.label)) button.text = item.label
            button.isLongClickable = item.hold != null
            if (button.contentDescription != item.description) button.contentDescription = item.description
            val style = Style(item.suggestion, item.recommended, item.icon, current.palette, current.face,
                current.scale, current.unit)
            if (styles[index] != style) {
                styles[index] = style
                if (item.suggestion) KeyboardCandidateTypography.apply(button)
                else button.textSize = 15f
                button.typeface = if (item.recommended) Typeface.create(current.face, 600, false) else current.face
                button.ellipsize = if (item.suggestion) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END
                button.minWidth = (48 * current.unit).roundToInt()
                val padding = ((if (item.suggestion) 4 else 8) * current.unit).roundToInt()
                button.setPadding(padding, 0, padding, 0)
                button.setTextColor(current.palette.text)
                val icon = item.icon?.let(context::getDrawable)?.mutate()
                val side = (18 * current.unit).roundToInt()
                icon?.setBounds(0, 0, side, side)
                icon?.setTint(current.palette.muted)
                button.setCompoundDrawablesRelative(icon, null, null, null)
                button.background = RippleDrawable(ColorStateList.valueOf(current.palette.pressed), null,
                    Appearance.background(Color.WHITE, 0f))
            }
        }
        if (moved) {
            scroll.scrollTo(0, 0)
            // A Button with a fixed width can update its text without asking the strip to measure again.
            scroll.requestLayout()
        }
    }

    private fun updateAddWordButton(word: String?, current: State) {
        val description = word?.let { context.getString(R.string.keyboard_dictionary_add_word, it) }
        if (addWordButton.contentDescription != description) {
            addWordButton.cancelPendingInputEvents()
            addWordButton.isPressed = false
            addWordButton.contentDescription = description
        }
        addWordButton.visibility = if (word == null) View.GONE else View.VISIBLE
        if (word == null) return

        val width = (48 * current.unit).roundToInt()
        if (addWordButton.layoutParams.width != width) {
            addWordButton.layoutParams = addWordButton.layoutParams.apply { this.width = width }
            val padding = (10 * current.unit).roundToInt()
            addWordButton.setPadding(padding, 0, padding, 0)
        }
        addWordButton.imageTintList = ColorStateList.valueOf(current.palette.muted)
        addWordButton.background = RippleDrawable(ColorStateList.valueOf(current.palette.pressed), null,
            Appearance.background(Color.WHITE, 0f))
    }
}
