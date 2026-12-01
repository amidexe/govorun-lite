// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.editor.nearSpace
import ru.govorun.keyboard.editor.spaceEntryDistance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardEmojiSettingsActivity
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyboardSurface.EmojiDrag
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette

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
    emojiDrag = EmojiDrag(key, downX, downY)
    held = true
    invalidate()
    return true
}

internal fun KeyboardSurface.showEmojiPinAction(key: KeyArea): Boolean {
    if (!emojiHistoryAllowed || !emojiPanel.canPin(key.value)) return false
    emojiPinPopup.show(key, emojiPanel.isPinned(key.value))
    return true
}

internal fun KeyboardSurface.activate(value: String) {
    if (value.isEmpty()) return
    if (emoji) {
        if (emojiPanel.select(value)) { rebuild(); return }
        if (emojiHistoryAllowed) emojiPanel.record(value)
    }
    action(value)
}

internal fun KeyboardSurface.trackEmojiTouch(x: Float, y: Float) {
    val dx = x - downX
    val dy = y - downY
    val moved = hypot(dx, dy) >= 8 * d
    val drag = emojiDrag
    if (drag != null) {
        drag.moved = drag.moved || moved
        drag.x = x
        drag.y = y
        val edge = if (drag.moved && emojiPanel.canReorder(drag.key.value)) emojiPanel.dragEdge(y) else 0
        if (drag.edge != edge) {
            handler.removeCallbacks(scrollDuringEmojiDrag)
            drag.edge = edge
            if (edge != 0) handler.postDelayed(scrollDuringEmojiDrag, 320)
        }
        invalidate()
        return
    }
    val tabs = emojiPanel.inTabs(downX, downY)
    if (!tabs && !emojiPanel.inGrid(downX, downY)) return
    if (!emojiScrolling && !moved) return
    emojiScrolling = true
    handler.removeCallbacks(alternate)
    held = true
    val distance = if (tabs) dx else dy
    val delta = emojiScrollDistance - distance
    emojiScrollDistance = distance
    if (if (tabs) emojiPanel.scrollTabs(delta) else emojiPanel.scrollGrid(delta)) rebuildKeys()
}

internal fun KeyboardSurface.finishEmojiTouch(x: Float, y: Float): Boolean {
    trackEmojiTouch(x, y)
    val drag = emojiDrag ?: return false
    if (drag.moved) {
        val target = keys.firstOrNull { it.rect.contains(x, y) && emojiPanel.canReorder(it.value) }
        if (target != null) emojiPanel.move(drag.key.value, target.value)
        rebuild()
    } else {
        cancelTouch()
        showEmojiPinAction(drag.key)
    }
    return true
}

internal fun KeyboardSurface.drawEmojiDrag(canvas: Canvas, palette: Palette) {
    val drag = emojiDrag ?: return
    if (!drag.moved || !emojiPanel.canReorder(drag.key.value)) return
    val radius = 21 * d
    val x = drag.x.coerceIn(radius, (width - radius).coerceAtLeast(radius))
    val y = (drag.y - 25 * d).coerceIn(radius, (height - radius).coerceAtLeast(radius))
    paint.color = palette.pressed
    canvas.drawCircle(x, y, radius, paint)
    paint.color = palette.text
    paint.typeface = android.graphics.Typeface.DEFAULT
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = 25 * d
    canvas.drawText(drag.key.value, x, y + KeyboardTypography.inkCenterOffset(paint, drag.key.value), paint)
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
        val key = down
        if (key?.value == "Пробел" && !nearSpace(key, x, y)) {
            spaceCursorBlocked = true
            spaceAbandoned = true
        }
        if (abs(y - downY) < spaceEntryDistance() || y < letterTop || y >= letterBottom ||
            keys.none { it.rect.contains(x, y) && isLetter(it) }
        ) return
        if (movedSpace) {
            movedSpace = false
            if (!finishCursor(true)) {
                edgeStart = false
                return
            }
        }
        // Keep the model's starting point in the letter grid. The visual trail has its own history.
        trace.clear()
        swiping = true
        handler.removeCallbacksAndMessages(null)
    }
    if (trace.size < 2048) trace.add(normalized(x, minOf(y, spaceTraceCeiling), time))
}
