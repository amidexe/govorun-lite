// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import android.widget.LinearLayout
import ru.govorun.keyboard.R
import ru.govorun.keyboard.editor.spaceEntryDistance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardEmojiSettingsActivity
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.performKeyboardHaptic

internal fun KeyboardSurface.openEmojiSettings() {
    context.startActivity(android.content.Intent(context, KeyboardEmojiSettingsActivity::class.java)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun KeyboardSurface.holdEmoji(key: KeyArea): Boolean {
    if (!emoji) return false
    if (key.value == KeyboardEmojiPanel.FAVORITES_TAB) {
        cancelTouch()
        openEmojiSettings()
        return true
    }
    if (!emojiHistoryAllowed || !emojiPanel.canPin(key.value)) return false
    emojiDrag = emojiPanel.beginDrag(key, downX, downY) ?: return false
    performKeyboardHaptic()
    held = true
    invalidate()
    return true
}

// Opening the menu is deliberately side-effect free. Only a separate, explicit tap can edit pins.
internal fun KeyboardSurface.showEmojiActions(key: KeyArea): Boolean {
    if (!emoji || !emojiHistoryAllowed || !emojiPanel.canPin(key.value)) return false
    val root = overlayHost as? LinearLayout ?: return false
    if (!isShown || !isAttachedToWindow || keyMenu != null) return false
    val value = key.value
    val pin = !emojiPanel.isPinned(value)
    val label = context.getString(if (pin) R.string.keyboard_clipboard_pin else R.string.keyboard_clipboard_unpin)
    val ui = KeyboardToolViews(context)
    val cell = Rect().also(key.rect::roundOut)
    lateinit var menu: View
    val item = ui.menuItem(null, label) {
        if (keyMenu !== menu) return@menuItem
        dismissKeyMenu()
        if (isShown && emoji && emojiHistoryAllowed && emojiPanel.setPinned(value, pin)) {
            performKeyboardHaptic()
            rebuild()
        }
    }
    item.contentDescription = "$label $value"
    menu = ui.contextMenu(this, cell, listOf(item), ::dismissKeyMenu) ?: return false
    keyMenu = menu
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    root.addView(menu, LinearLayout.LayoutParams(-1, 0))
    menu.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    return true
}

internal fun KeyboardSurface.dismissKeyMenu() {
    val menu = keyMenu ?: return
    keyMenu = null
    (menu.parent as? ViewGroup)?.removeView(menu)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
}

internal fun KeyboardSurface.activate(value: String) {
    if (value.isEmpty()) return
    if (emoji) {
        if (emojiSearching && value == KeyboardEmojiPanel.CLOSE) {
            closeEmojiSearch()
            return
        }
        if (value == KeyboardEmojiPanel.SETTINGS) { openEmojiSettings(); return }
        if (emojiPanel.select(value, russian)) {
            requestLayout()
            rebuild()
            return
        }
        if (value == KeyboardEmojiPanel.CLOSE) { action("АБВ"); return }
        if (emojiSearching && !emojiPanel.canPin(value)) {
            emojiPanel.typeSearch(value)
            rebuild()
            return
        }
        if (emojiHistoryAllowed) emojiPanel.record(value)
    }
    action(value.digitLabel() ?: value)
}

internal fun KeyboardSurface.trackEmojiTouch(x: Float, y: Float) {
    val dx = x - downX
    val dy = y - downY
    val drag = emojiDrag
    if (drag != null) {
        drag.moved = drag.moved || hypot(dx, dy) >= touchSlop
        drag.x = x
        drag.y = y
        val edge = if (drag.moved && drag.section != null) emojiPanel.dragEdge(drag) else 0
        if (drag.edge != edge) {
            removeCallbacks(scrollDuringEmojiDrag)
            drag.edge = edge
            drag.lastFrame = 0L
            if (edge != 0) postOnAnimationDelayed(scrollDuringEmojiDrag, 320)
        }
        val target = if (drag.moved) emojiPanel.dropTarget(drag, touchSlop) else null
        if (drag.section != null && target != drag.target) {
            emojiPanel.animateReorder(drag.section) {
                drag.target = target
                rebuildKeys()
            }
        } else invalidate()
        return
    }
    val tabs = emojiPanel.inTabs(downX, downY)
    if (!tabs && !emojiPanel.inGrid(downX, downY)) return
    val distance = if (tabs || emojiSearching) dx else dy
    val key = down
    val emojiSlop = if (key != null && emojiPanel.canPin(key.value)) minOf(key.rect.width(), key.rect.height()) / 4 else 0f
    if (!emojiScrolling && abs(distance) < maxOf(touchSlop, emojiSlop)) return
    emojiScrolling = true
    handler.removeCallbacks(alternate)
    held = true
    val delta = emojiScrollDistance - distance
    emojiScrollDistance = distance
    if (if (tabs) emojiPanel.scrollTabs(delta) else emojiPanel.scrollGrid(delta)) rebuildKeys()
}

internal fun KeyboardSurface.finishEmojiTouch(x: Float, y: Float): Boolean {
    val drag = emojiDrag ?: return false
    trackEmojiTouch(x, y)
    removeCallbacks(scrollDuringEmojiDrag)
    emojiDrag = null
    if (drag.moved) {
        val section = drag.section
        val target = drag.target
        if (section != null && target != null) {
            emojiPanel.animateReorder(section, drag) {
                if (target != drag.key.value) emojiPanel.move(section, drag.key.value, target)
                rebuild()
            }
        } else rebuild()
    } else {
        cancelTouch()
        showEmojiActions(drag.key)
    }
    return true
}

internal fun KeyboardSurface.drawEmojiDrag(canvas: Canvas, palette: Palette) {
    val drag = emojiDrag ?: return
    if (drag.section == null) return
    paint.typeface = Typeface.DEFAULT
    paint.textSize = emojiPanel.glyphSize
    paint.drawEmojiLabel(canvas, drag.key.value, drag.centerX, drag.centerY, palette.text, Paint.Align.CENTER)
}

internal fun KeyboardSurface.isLetter(key: KeyArea?): Boolean = key?.value?.singleOrNull()?.let {
    it in swipeAlphabet
} == true

internal fun KeyboardSurface.beginHeaderSwipe(event: MotionEvent, left: Int, top: Int): Boolean {
    if (!acceptsWordSwipes) return false
    // Keep the first letter even when Android batches its sample with the next move.
    var started = false
    for (sample in 0..event.historySize) {
        val current = sample == event.historySize
        val x = (if (current) event.x else event.getHistoricalX(sample)) - left
        val y = (if (current) event.y else event.getHistoricalY(sample)) - top
        if (!started) {
            // The first row's touch rectangles can extend above the surface.
            if (y < 0f || !isSwipeLetterAt(x, y)) continue
            cancelTouch()
            typingPointer = event.getPointerId(0)
            typingDownTime = event.downTime
            edgeStart = true
            swiping = true
            started = true
        }
        val time = if (current) event.eventTime else event.getHistoricalEventTime(sample)
        recordSample(x, y, time)
    }
    if (!started) return false
    invalidate()
    overlayHost?.invalidate()
    return true
}

private fun KeyboardSurface.isSwipeLetterAt(x: Float, y: Float) =
    y >= letterTop && y < letterBottom && keys.any { it.rect.contains(x, y) && isLetter(it) }

// Crossing the view boundary is not enough to start a word. Keep the whole trace
// for real strokes, including a turn that finishes back on the starting key.
internal fun KeyboardSurface.isShortHeaderEntry(x: Float, y: Float): Boolean {
    val first = trace.firstOrNull() ?: return true
    val height = letterBottom - letterTop
    val startX = first.x * width
    val startY = first.y * height + letterTop
    if (KeyboardTouchPolicy.leftTapArea(startX - x, startY - y, touchSlop)) return false
    return trace.none {
        KeyboardTouchPolicy.leftTapArea(it.x * width - startX, it.y * height + letterTop - startY, touchSlop)
    }
}

internal fun KeyboardSurface.isStraightPullPastLetters(x: Float, y: Float): Boolean {
    if (y < letterBottom) return false
    // A downward pull across the entire letter grid used to fold the keyboard.
    // A horizontal stroke or a turn back toward the letters still belongs to typing.
    val verticalSlop = touchSlop / (letterBottom - letterTop).coerceAtLeast(1f)
    var furthestY = 0.0
    for (point in trace) {
        if (abs(point.x * width - x) > touchSlop || point.y < furthestY - verticalSlop) return false
        furthestY = maxOf(furthestY, point.y)
    }
    return true
}

// Keep the legacy packet budget separate from the current input and recording limit.
internal const val MAX_WORD_SWIPE_POINTS = 2048 + 1
internal const val MAX_STROKE_POINTS = 8192 + 1

internal fun KeyboardSurface.recordHistory(event: MotionEvent) {
    for (i in 0 until event.historySize) {
        recordSample(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalEventTime(i))
    }
}

internal fun KeyboardSurface.recordMove(event: MotionEvent) {
    recordHistory(event)
    recordSample(event.x, event.y, event.eventTime)
    if (swiping) swipePreview?.move(event.x, event.y)
}

private fun KeyboardSurface.recordSample(x: Float, y: Float, time: Long) {
    visualTrail.add(x, y, time)
    if (edgeStart && !swiping && !movedSpace) {
        if (down?.value == "Пробел" && (spaceCursor.startedAlongSpace ||
                cursorEnabledForTouch && !spaceCursor.acceptsSwipe(time - typingDownTime))
        ) return
        if (abs(y - downY) < spaceEntryDistance() || !isSwipeLetterAt(x, y)) return
        // Keep the model's starting point in the letter grid. The visual trail has its own history.
        trace.clear()
        traceOverflow = false
        swiping = true
        handler.removeCallbacksAndMessages(null)
    }
    // Reserve the last slot for UP. Never decode a path with a missing middle.
    if (trace.size < MAX_STROKE_POINTS - 1) trace.add(normalized(x, y, time))
    else traceOverflow = true
}
