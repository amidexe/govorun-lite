// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.editor.spaceEntryDistance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardEmojiSettingsActivity
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyboardSurface.EmojiDrag
import ru.govorun.keyboard.KeyboardTypography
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
    val section = emojiPanel.reorderSection(key)
    emojiDrag = EmojiDrag(key, section, downX, downY)
    if (section != null) performKeyboardHaptic()
    held = true
    invalidate()
    return true
}

internal fun KeyboardSurface.toggleEmojiPin(key: KeyArea): Boolean {
    if (!emojiHistoryAllowed || !emojiPanel.canPin(key.value)) return false
    emojiPanel.togglePin(key.value)
    rebuild()
    performKeyboardHaptic()
    return true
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
    action(value)
}

internal fun KeyboardSurface.trackEmojiTouch(x: Float, y: Float) {
    val dx = x - downX
    val dy = y - downY
    val drag = emojiDrag
    if (drag != null) {
        val rect = drag.key.rect
        val dragSlop = maxOf(touchSlop, minOf(rect.width(), rect.height()) * .32f)
        drag.moved = drag.moved || hypot(dx, dy) >= dragSlop
        drag.x = x
        drag.y = y
        val edge = if (drag.moved && drag.section != null) emojiPanel.dragEdge(y) else 0
        if (drag.edge != edge) {
            handler.removeCallbacks(scrollDuringEmojiDrag)
            drag.edge = edge
            if (edge != 0) handler.postDelayed(scrollDuringEmojiDrag, 320)
        }
        val target = if (drag.moved) drag.section?.let {
            emojiPanel.dropTarget(it, drag.key.value, drag.centerX, drag.centerY)
        } else null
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
    emojiDrag = null
    if (drag.moved) {
        val section = drag.section
        val target = drag.target
        if (section != null && target != null) emojiPanel.move(section, drag.key.value, target)
        rebuild()
    } else toggleEmojiPin(drag.key)
    return true
}

internal fun KeyboardSurface.drawEmojiDrag(canvas: Canvas, palette: Palette) {
    val drag = emojiDrag ?: return
    if (drag.section == null) return
    paint.color = palette.text
    paint.typeface = android.graphics.Typeface.DEFAULT
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = emojiPanel.glyphSize
    // Raise the glyph above the finger. The gap in the grid shows where it will be inserted.
    val baseline = drag.centerY - paint.textSize + KeyboardTypography.inkCenterOffset(paint, drag.key.value)
    canvas.drawText(drag.key.value, drag.centerX, baseline, paint)
}

internal fun KeyboardSurface.isLetter(key: KeyArea?): Boolean = key?.value?.singleOrNull()?.let {
    it in swipeAlphabet
} == true

internal fun KeyboardSurface.recordMove(event: MotionEvent) {
    for (i in 0 until event.historySize) {
        recordSample(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalEventTime(i))
    }
    recordSample(event.x, event.y, event.eventTime)
}

private fun KeyboardSurface.recordSample(x: Float, y: Float, time: Long) {
    visualTrail.add(x, y, time)
    if (edgeStart && !swiping && !movedSpace) {
        if (abs(y - downY) < spaceEntryDistance() || y < letterTop || y >= letterBottom ||
            keys.none { it.rect.contains(x, y) && isLetter(it) }
        ) return
        // Keep the model's starting point in the letter grid. The visual trail has its own history.
        trace.clear()
        swiping = true
        handler.removeCallbacksAndMessages(null)
    }
    if (trace.size < 2048) trace.add(normalized(x, minOf(y, spaceTraceCeiling), time))
}
