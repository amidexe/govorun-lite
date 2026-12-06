// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.editor.*
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.performKeyboardHaptic

internal fun KeyboardSurface.routeKeyboardTouch(e: MotionEvent): Boolean {
    if (themePreview != null) return false
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            typingPointer = e.getPointerId(0)
            typingDownTime = e.eventTime
            return handleStroke(e)
        }
        MotionEvent.ACTION_CANCEL -> {
            if (emoji) emojiScroll.cancel()
            typingPointer = -1
            if (movedSpace) {
                finishCursor(false)
                movedSpace = false
            }
            cancelTouch()
            return true
        }
        MotionEvent.ACTION_POINTER_DOWN -> {
            val previous = e.findPointerIndex(typingPointer)
            val next = e.actionIndex
            val nextKey = hitKey(e.getX(next), e.getY(next))
            // A second thumb can land before the first one lifts. Finish the preceding tap in
            // press order. A drag, hold or popup continues to belong to its original pointer.
            val key = down
            val pending = previous >= 0 && key != null && !held && !movedSpace && deleteDrag.count == null
            // A slide from Space may already have seeded a swipe with one point.
            val rejectedSpace = pending && key?.value == "Пробел" &&
                (!swiping || (edgeStart && trace.size == 1)) &&
                (spaceAbandoned || !spaceTap(key, e.getX(previous), e.getY(previous)))
            val settledLetter = pending && key != null && isLetter(key) &&
                !movedIntoAnotherLetter(key, e.getX(previous), e.getY(previous))
            val roll = pending && !swiping && !spaceAbandoned && !rejectedSpace &&
                (key?.value == "Пробел" || settledLetter || hitKey(e.getX(previous), e.getY(previous)) === key)
            val emojiTap = emoji && nextKey != null && emojiPanel.canPin(nextKey.value) &&
                (typingPointer == -1 || key?.let { emojiPanel.canPin(it.value) } == true)
            if ((wordSwipeLayout || emojiTap) && nextKey != null &&
                (typingPointer == -1 || roll || (rejectedSpace && isLetter(nextKey)))) {
                if (roll) singlePointer(e, previous, MotionEvent.ACTION_UP)
                typingPointer = e.getPointerId(next)
                typingDownTime = e.eventTime
                singlePointer(e, next, MotionEvent.ACTION_DOWN)
            }
            return true
        }
    }
    val index = e.findPointerIndex(typingPointer)
    if (index < 0) return true
    val action = when (e.actionMasked) {
        MotionEvent.ACTION_POINTER_UP -> if (index == e.actionIndex) MotionEvent.ACTION_UP else return true
        else -> e.actionMasked
    }
    if (action == MotionEvent.ACTION_UP) typingPointer = -1
    return if (e.pointerCount == 1 && e.actionMasked == action) handleStroke(e)
    else singlePointer(e, index, action)
}

private fun KeyboardSurface.singlePointer(e: MotionEvent, index: Int, action: Int): Boolean {
    val history = if (action == MotionEvent.ACTION_MOVE) e.historySize else 0
    val event = if (history == 0) {
        MotionEvent.obtain(typingDownTime, e.eventTime, action, e.getX(index), e.getY(index), e.metaState)
    } else {
        MotionEvent.obtain(typingDownTime, e.getHistoricalEventTime(0), action,
            e.getHistoricalX(index, 0), e.getHistoricalY(index, 0), e.metaState).apply {
            for (i in 1 until history) addBatch(e.getHistoricalEventTime(i),
                e.getHistoricalX(index, i), e.getHistoricalY(index, i), 1f, 1f, e.metaState)
            addBatch(e.eventTime, e.getX(index), e.getY(index), 1f, 1f, e.metaState)
        }
    }
    return try { handleStroke(event) } finally { event.recycle() }
}

private fun KeyboardSurface.movedIntoAnotherLetter(key: KeyArea, x: Float, y: Float): Boolean {
    val dx = x - downX
    val dy = y - downY
    if (hypot(dx, dy) < touchSlop || hypot(dx / key.rect.width(), dy / key.rect.height()) < .72f) return false
    val hitY = if (seamSpace != null && seamLetter != null && y >= letterBottom &&
        y <= letterBottom + key.rect.height() * .4f && abs(dx) >= 2 * abs(dy)) letterBottom - 1f else y
    return keys.any { it !== key && it.rect.contains(x, hitY) && isLetter(it) }
}

private fun KeyboardSurface.handleStroke(e: MotionEvent): Boolean {
    if ((e.actionMasked == MotionEvent.ACTION_MOVE || e.actionMasked == MotionEvent.ACTION_UP) &&
        down?.value == "⇧" && hitKey(e.x, e.y) !== down) {
        cancelTouch()
        return true
    }
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            cancelTouch(); down = hitKey(e.x, e.y)
            pressSounds.down(down?.value)
            downX = e.x; downY = e.y
            if (emoji) emojiScroll.begin(e)
            operatorDownScroll = operatorScroll
            edgeStart = acceptsWordSwipes && ((e.y < letterTop && down?.let(::isLetter) != true) || e.y >= letterBottom)
            beginBottomGesture(e)
            if (spaceLanguageSwipeForTouch && spaceCursor.holdDelayMs > 0L) {
                handler.postAtTime(spaceCursorHold, e.eventTime + spaceCursor.holdDelayMs)
            }
            trace.add(normalized(e.x, e.y, e.eventTime))
            visualTrail.add(e.x,e.y,e.eventTime)
            if (down?.value == "⌫" && !emojiSearching) {
                pendingDelete = !privateField && Appearance.prefs(context).getBoolean(KeyboardPreferences.GESTURE_DELETE, true)
                repeatDelete.start(this, down!!.rect)
            }
            else down?.let { key ->
                val delay = when {
                    holdsEmoji(key.value) -> KeyboardPreferences.symbolHoldMs(Appearance.prefs(context)).let {
                        if (it > 0) it else KeyboardPreferences.DEFAULT_SYMBOL_HOLD_MS
                    }
                    key.value == "Пробел" -> 0
                    emoji || key.value == "⇧" -> 500
                    numeric -> 0
                    else -> KeyboardPreferences.symbolHoldMs(Appearance.prefs(context))
                }
                if (delay > 0) handler.postAtTime(alternate, e.eventTime + delay)
            }
            if (down != null) performKeyboardHaptic()
        }
        MotionEvent.ACTION_MOVE -> {
            if (repeatDelete.move(e.x, e.y)) return true
            if (emoji) {
                emojiScroll.sample(e)
                trackEmojiTouch(e.x, e.y)
            }
            if (symbolPopup.isShowing) { symbolPopup.move(e.x, e.y); return true }
            if (!swiping && !held && down?.value == "Пробел" && !numeric && page != KeyboardPage.NUMBER_PAD) {
                val showingCursorFeedback = cursorFeedback
                moveOnSpace(e)
                if (cursorFeedback || movedSpace) {
                    if (showingCursorFeedback != cursorFeedback) invalidate()
                    return true
                }
            }
            if (seamSpace != null) routeBottomDrag(e)
            if (edgeStart) recordMove(e)
            if (edgeStart && swiping) {
                invalidate()
                overlayHost?.invalidate()
                return true
            }
            if (pendingDelete && !held) {
                updateDeleteDrag(e.x, e.y)
            } else if (down?.operator == true) {
                val step = (operatorRail?.height() ?: 0f) / 4
                if (step > 0 && (held || abs(e.y - downY) > 8 * d)) {
                    held = true
                    operatorScroll = (operatorDownScroll + (downY - e.y) / step).coerceIn(0f, 2f)
                    updateOperators()
                }
            } else if (wordSwipeLayout && isLetter(down)) {
                val canSwipe = acceptsWordSwipes
                if (!swiping && movedIntoAnotherLetter(down!!, e.x, e.y)) {
                    if (canSwipe) swiping = true else held = true
                    handler.removeCallbacks(alternate)
                }
                if (canSwipe) recordMove(e)
            }
            invalidate()
            if (swiping) overlayHost?.invalidate()
        }
        MotionEvent.ACTION_UP -> {
            if (repeatDelete.finish(e.x, e.y)) { cancelTouch(); performClick(); return true }
            if (symbolPopup.isShowing) { symbolPopup.finish(e.x, e.y); cancelTouch(); performClick(); return true }
            if (emoji) {
                emojiScroll.release(e, emojiScrolling)
                if (finishEmojiTouch(e.x, e.y)) return true
            }
            handler.removeCallbacksAndMessages(null)
            if (pendingDelete && !held) updateDeleteDrag(e.x, e.y)
            val wordSwipe = swiping
            if (wordSwipe) {
                trace.add(normalized(e.x, minOf(e.y, spaceTraceCeiling), e.eventTime))
                visualTrail.add(e.x, e.y, e.eventTime)
                visualTrail.release()
                swipe(trace.toList())
            }
            else if (deleteDrag.count != null) {
                val commit = (deleteDrag.count ?: 0) > 0
                deleteDrag.reset()
                finishDelete(commit)
            } else if (!held && !movedSpace) down?.let { key ->
                if (swipesLanguage(key, e)) {
                    activate("Язык")
                } else if (canReleaseTap(key, e)) {
                    keepShortTapPreview()
                    activateTap(key, e.x, e.y, e.eventTime)
                }
            }
            if (movedSpace) {
                moveOnSpace(e)
                finishCursor(false)
                movedSpace = false
            }
            cancelTouch(keepTrail=wordSwipe, keepReleasedPreview=true); performClick()
        }
        MotionEvent.ACTION_CANCEL -> cancelTouch()
    }; return true
}

private fun KeyboardSurface.updateDeleteDrag(x: Float, y: Float) {
    val previous = deleteDrag.count
    val count = deleteDrag.update(downX - x, y - downY, d) ?: return
    if (previous == null) repeatDelete.stop()
    if (count != previous && (previous != null || count > 0)) previewDelete(count)
}

internal fun KeyboardSurface.cancelEditorGesture() {
    lastLetterReleaseTime = null
    if (down?.value == "⌫" || down?.value == "Пробел") {
        typingPointer = -1
        cancelTouch()
    }
}

internal fun KeyboardSurface.cancelTouch(keepTrail: Boolean=false, keepReleasedPreview: Boolean=false) {
    if (!keepReleasedPreview) releasedPreview = null
    val hadEmojiPreview = emojiDrag?.target != null
    if (emojiDrag != null) emojiPanel.cancelReorderMotion()
    emojiDrag = null
    emojiScrollDistance = 0f
    emojiScrolling = false
    symbolPopup.dismiss()
    pressSounds.cancel()
    repeatDelete.stop()
    if (deleteDrag.count != null) finishDelete(false)
    if (movedSpace) finishCursor(true)
    handler.removeCallbacksAndMessages(null)
    trace.clear()
    if (keepTrail) handler.postDelayed(expireTrail, SwipeTrail.MAX_FADE_MILLIS)
    else visualTrail.clear()
    down = null; swiping = false; movedSpace = false; held = false
    spaceAbandoned = false; spaceCursorBlocked = false; edgeStart = false
    spaceLanguageSwipeForTouch = false
    pendingDelete = false; deleteDrag.reset()
    if (hadEmojiPreview) rebuildKeys() else invalidate()
    overlayHost?.invalidate()
}
