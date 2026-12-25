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
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.performKeyboardHaptic
import ru.govorun.keyboard.swipeSnapshot
import ru.govorun.keyboard.ui.KeyboardTouchPolicy.Handoff
import ru.govorun.keyboard.ui.KeyboardTouchPolicy.Owner

// Evaluate the same state on UP and POINTER_DOWN. The trackpad keeps ownership
// across a pointer change, including the interval before the first cursor step.
private fun KeyboardSurface.touchOwner() = KeyboardTouchPolicy.owner(
    swiping, deleteDrag.count != null, cursorFeedback || spaceCursorStarted || movedSpace, held,
)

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
            cancelTouch()
            return true
        }
        MotionEvent.ACTION_POINTER_DOWN -> {
            val previous = e.findPointerIndex(typingPointer)
            val owner = touchOwner()
            val next = e.actionIndex
            val key = down
            // A gesture already in progress never needs a speculative dictionary query.
            val nextKey = if (owner == Owner.TAP || typingPointer == -1) hitKey(e.getX(next), e.getY(next)) else null
            val nextLetter = isLetter(nextKey)
            val pending = previous >= 0 && key != null && owner == Owner.TAP
            val rolledSpace = pending && key?.value == "Пробел" && nextLetter &&
                canRollSpaceWithDrift(key, e.getX(previous), e.getY(previous), e.eventTime - typingDownTime)
            val rejectedSpace = pending && key?.value == "Пробел" && !rolledSpace &&
                (spaceAbandoned || !spaceTap(key, e.getX(previous), e.getY(previous)))
            val settled = pending && key != null && (!spaceAbandoned || rolledSpace) && when {
                key.value == "Пробел" -> true
                isLetter(key) -> !movedIntoAnotherLetter(key, e.getX(previous), e.getY(previous), e.eventTime)
                key.value == "⇧" -> KeyboardTouchPolicy.stillOnKey(key, e.getX(previous), e.getY(previous), touchSlop)
                else -> hitKey(e.getX(previous), e.getY(previous)) === key
            }
            val emojiTap = emoji && nextKey != null && emojiPanel.canPin(nextKey.value) &&
                (typingPointer == -1 || key?.let { emojiPanel.canPin(it.value) } == true)
            val action = KeyboardTouchPolicy.handoff(owner, typingPointer != -1,
                nextKey != null && (wordSwipeLayout || emojiTap), settled, rejectedSpace, nextLetter)
            when (action) {
                Handoff.KEEP -> Unit
                Handoff.SELECT_RANGE -> if (previous >= 0 && !cursorSelecting) {
                    cursorSelecting = true
                    if (trackpadSelectionStarted) reanchorTrackpad(e, next)
                }
                Handoff.TAKE, Handoff.FINISH_AND_TAKE -> {
                    if (action == Handoff.FINISH_AND_TAKE) singlePointer(e, previous, MotionEvent.ACTION_UP)
                    typingPointer = e.getPointerId(next)
                    typingDownTime = e.eventTime
                    // Resolve the new landing against the just-committed prefix.
                    singlePointer(e, next, MotionEvent.ACTION_DOWN)
                }
            }
            return true
        }
    }
    val index = e.findPointerIndex(typingPointer)
    if (index < 0) return true
    if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && cursorFeedback) {
        val promoted = index == e.actionIndex
        val remaining = if (!promoted) index else if (index == 0) 1 else 0
        if (promoted) reanchorTrackpad(e, remaining)
        cursorSelecting = e.pointerCount > 2
        return true
    }
    if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && index != e.actionIndex) {
        return true
    }
    val action = when (e.actionMasked) {
        MotionEvent.ACTION_POINTER_UP -> MotionEvent.ACTION_UP
        else -> e.actionMasked
    }
    if (action == MotionEvent.ACTION_UP) typingPointer = -1
    // Android keeps the first finger's down time even after only the next finger remains.
    return if (e.pointerCount == 1 && e.actionMasked == action && e.downTime == typingDownTime) handleStroke(e)
    else singlePointer(e, index, action)
}

// Android splits the pointers between the header and the keys. Finish a stationary
// letter before the row gets its DOWN, just as for two overlapping letter taps.
internal fun KeyboardSurface.finishLetterBeforePick(event: MotionEvent) {
    val index = event.findPointerIndex(typingPointer)
    val key = down ?: return
    if (index < 0 || !wordSwipeLayout || !isLetter(key) || touchOwner() != Owner.TAP ||
        spaceAbandoned || symbolPopup.isShowing) return
    val x = event.getX(index) - left
    val y = event.getY(index) - top
    if (KeyboardTouchPolicy.leftTapArea((x - downX).toDouble(), (y - downY).toDouble(), touchSlop)) return
    val release = MotionEvent.obtain(typingDownTime, event.eventTime, MotionEvent.ACTION_UP, x, y, event.metaState)
    typingPointer = -1
    try { handleStroke(release) } finally { release.recycle() }
}

private fun KeyboardSurface.reanchorTrackpad(event: MotionEvent, index: Int) {
    typingPointer = event.getPointerId(index)
    spaceCursor.resumePrecisely(event.getX(index), event.getY(index), event.eventTime)
}

private fun KeyboardSurface.singlePointer(e: MotionEvent, index: Int, action: Int): Boolean {
    val history = if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) e.historySize else 0
    val event = if (history == 0) {
        MotionEvent.obtain(typingDownTime, e.eventTime, action, e.getX(index), e.getY(index), e.metaState)
    } else {
        MotionEvent.obtain(typingDownTime, e.getHistoricalEventTime(0), MotionEvent.ACTION_MOVE,
            e.getHistoricalX(index, 0), e.getHistoricalY(index, 0), e.metaState).apply {
            for (i in 1 until history) addBatch(e.getHistoricalEventTime(i),
                e.getHistoricalX(index, i), e.getHistoricalY(index, i), 1f, 1f, e.metaState)
            addBatch(e.eventTime, e.getX(index), e.getY(index), 1f, 1f, e.metaState)
            this.action = action
        }
    }
    return try { handleStroke(event) } finally { event.recycle() }
}

private fun KeyboardSurface.movedIntoAnotherLetter(key: KeyArea, x: Float, y: Float, time: Long): Boolean {
    val dx = x - downX
    val dy = y - downY
    val gap = if (russian && !edgeStart && lastLetterTapTime() != null) {
        lastLetterReleaseTime?.let { typingDownTime - it }
    } else null
    if (!KeyboardTouchPolicy.crossedLetter(
            dx, dy, key.rect.width(), key.rect.height(), touchSlop,
            gap, time - typingDownTime, ViewConfiguration.getTapTimeout(),
        )) return false
    val hitY = if (seamSpace != null && seamLetter != null && y >= letterBottom &&
        y <= letterBottom + key.rect.height() * .4f && abs(dx) >= 2 * abs(dy)) letterBottom - 1f else y
    if (keys.none { it !== key && it.rect.contains(x, hitY) && isLetter(it) }) return false
    if (gap != null && gap >= 0 && acceptsWordSwipes &&
        KeyboardStrokeIntent.inTapRun(typedLetterCount(), lastLetterTapTime(), typingDownTime, ViewConfiguration.getTapTimeout()) &&
        liftingFromTap(key, x, y, time)) {
        deferredLetterSwipe = true
        return false
    }
    return true
}

private fun KeyboardSurface.liftingFromTap(key: KeyArea, x: Float, y: Float, time: Long) =
    KeyboardStrokeIntent.lifting(trace, width, letterBottom - letterTop, key.rect.width(), key.rect.height(),
        x - downX, y - downY, time - typingDownTime, ViewConfiguration.getTapTimeout(), touchSlop)

private fun KeyboardSurface.finishDeferredSwipe(e: MotionEvent) {
    if (swiping || held || edgeStart) return
    val key = down ?: return
    if (deferredLetterSwipe) {
        if (!liftingFromTap(key, e.x, e.y, e.eventTime) && acceptsWordSwipes) swiping = true
        return
    }
    val elapsed = e.eventTime - typingDownTime
    val timeout = ViewConfiguration.getTapTimeout()
    if (elapsed < timeout || !russian || !isLetter(key) || trace.size < 3 ||
        lastLetterReleaseTime?.let { typingDownTime - it < timeout } == true ||
        !acceptsWordSwipes || typedLetterCount() > 0) return
    fun inside(k: KeyArea, x: Float, y: Float) = k.rect.run {
        x >= left + touchSlop && x < right - touchSlop &&
            y >= top + touchSlop && y < bottom - touchSlop
    }
    if (!inside(key, downX, downY) ||
        keys.none { it !== key && isLetter(it) && inside(it, e.x, e.y) }) return
    swiping = KeyboardStrokeIntent.shortTraversal(
        trace, width, letterBottom - letterTop, key.rect.width(), key.rect.height(),
        e.x - downX, e.y - downY, elapsed, timeout, touchSlop,
    )
}

private fun KeyboardSurface.cancelLetterHoldOnMove(event: MotionEvent) {
    if (!handler.hasCallbacks(alternate)) return
    fun moved(x: Float, y: Float) = hypot(x - downX, y - downY) >= touchSlop
    if (moved(event.x, event.y) || (0 until event.historySize).any {
            moved(event.getHistoricalX(it), event.getHistoricalY(it))
        }) {
        handler.removeCallbacks(alternate)
    }
}

private fun KeyboardSurface.handleStroke(e: MotionEvent): Boolean {
    val pressed = down
    if ((e.actionMasked == MotionEvent.ACTION_MOVE || e.actionMasked == MotionEvent.ACTION_UP) &&
        pressed?.value == "⇧" && !KeyboardTouchPolicy.stillOnKey(pressed, e.x, e.y, touchSlop)) {
        cancelTouch()
        return true
    }
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            cancelTouch(); down = hitKey(e.x, e.y)
            if (wordSwipeLayout && !privateField && !rawKeyEditor) {
                adjacentTap = down?.let { KeyboardTouchPolicy.adjacentLetter(keys, it, e.x, e.y, ::isLetter, preferAdjacent) }
            }
            pressSounds.down((adjacentTap ?: down)?.value)
            downX = e.x; downY = e.y
            if (emoji) emojiScroll.begin(e)
            edgeStart = acceptsWordSwipes && (down?.value == "Пробел" ||
                e.y < letterTop && down?.let(::isLetter) != true || e.y >= letterBottom)
            beginBottomGesture(e)
            if (cursorEnabledForTouch) {
                handler.postAtTime(spaceCursorHold, e.eventTime + SpaceCursorGesture.HOLD_DELAY_MS)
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
            // A space press may become a trackpad. Give it just one cue once its owner is known.
            if (down != null && !cursorEnabledForTouch) performKeyboardHaptic()
        }
        MotionEvent.ACTION_MOVE -> {
            if (repeatDelete.move(e.x, e.y)) return true
            if (emoji) {
                emojiScroll.sample(e)
                trackEmojiTouch(e.x, e.y)
            }
            if (symbolPopup.isShowing) { symbolPopup.move(e.x, e.y); return true }
            if (!swiping && !held && down?.value == "Пробел" && !numeric) {
                val showingCursorFeedback = cursorFeedback
                moveOnSpace(e)
                if (showingCursorFeedback != cursorFeedback) invalidate()
                if (cursorFeedback) return true
            }
            val alreadySwiping = swiping
            if (seamSpace != null) routeBottomDrag(e)
            if (edgeStart) recordMove(e)
            if (edgeStart && swiping) {
                if (!alreadySwiping || overlayHost == null) invalidate()
                overlayHost?.invalidate()
                return true
            }
            if (pendingDelete && !held) {
                updateDeleteDrag(e.x, e.y)
            } else if (wordSwipeLayout && isLetter(down)) {
                val canSwipe = acceptsWordSwipes
                val wasHeld = held
                if (!swiping && movedIntoAnotherLetter(down!!, e.x, e.y, e.eventTime)) {
                    when {
                        canSwipe -> swiping = true
                        privateField || rawKeyEditor -> literalDrag = true
                        else -> held = true
                    }
                    handler.removeCallbacks(alternate)
                }
                if (canSwipe) {
                    if (!swiping) cancelLetterHoldOnMove(e)
                    recordMove(e)
                }
                // During a stroke the overlay owns the moving trail. A small motion
                // inside a letter changes neither its label nor its pressed state.
                if (alreadySwiping == swiping && held == wasHeld && !emoji) {
                    if (swiping) (overlayHost ?: this).invalidate()
                    return true
                }
            }
            invalidate()
            if (swiping) overlayHost?.invalidate()
        }
        MotionEvent.ACTION_UP -> {
            val repeatedDelete = repeatDelete.repeated
            if (repeatDelete.finish(e.x, e.y)) { cancelTouch(); performClick(); return true }
            if (repeatedDelete) performKeyboardHaptic(HapticFeedbackConstants.KEYBOARD_RELEASE)
            if (symbolPopup.isShowing) { symbolPopup.finish(e.x, e.y); cancelTouch(); performClick(); return true }
            if (emoji) {
                emojiScroll.release(e, emojiScrolling)
                if (finishEmojiTouch(e.x, e.y)) return true
            }
            handler.removeCallbacksAndMessages(null)
            if (pendingDelete && !held) updateDeleteDrag(e.x, e.y)
            finishDeferredSwipe(e)
            val owner = touchOwner()
            when (owner) {
                Owner.SWIPE -> {
                    // Android may deliver the final moves together with UP.
                    recordHistory(e)
                    trace.add(normalized(e.x, e.y, e.eventTime))
                    visualTrail.add(e.x, e.y, e.eventTime)
                    visualTrail.release()
                    if (traceOverflow) {
                        val start = trace.first().time.toLong()
                        onSwipeOverflow?.invoke(trace.size, start, (e.eventTime - start).toInt())
                    } else {
                        // Feedback belongs to the physical release, independent of decoder latency.
                        performKeyboardHaptic(HapticFeedbackConstants.KEYBOARD_RELEASE)
                        swipe(trace.swipeSnapshot(released = true))
                    }
                }
                Owner.DELETE -> {
                    val commit = (deleteDrag.count ?: 0) > 0
                    deleteDrag.reset()
                    finishDelete(commit)
                }
                Owner.TAP -> down?.let { key ->
                    val spaceAction = spaceSwipe(key, e)
                    if (spaceAction != null) {
                        if (cursorEnabledForTouch) performKeyboardHaptic()
                        activate(spaceAction)
                    } else if (literalDrag) {
                        // A raw editor accepts one literal letter, never a decoded word.
                        val end = keys.firstOrNull { it.rect.contains(e.x, e.y) && isLetter(it) }
                        if (end != null) activate(if (rawKeyEditor) end.value else key.value)
                    } else if (canReleaseTap(key, e)) {
                        if (cursorEnabledForTouch) performKeyboardHaptic()
                        keepShortTapPreview()
                        activateTap(key, e.x, e.y, e.eventTime)
                    }
                }
                Owner.TRACKPAD, Owner.HOLD -> Unit
            }
            if (spaceCursorStarted) {
                finishCursor(false)
                spaceCursorStarted = false
                movedSpace = false
            }
            cancelTouch(keepTrail = owner == Owner.SWIPE && !traceOverflow, keepReleasedPreview = true); performClick()
        }
        MotionEvent.ACTION_CANCEL -> cancelTouch()
    }; return true
}

private fun KeyboardSurface.updateDeleteDrag(x: Float, y: Float) {
    val previous = deleteDrag.count
    val count = deleteDrag.update(downX - x, y - downY, d) ?: return
    if (previous == null) repeatDelete.stop()
    if (count != previous && (previous != null || count > 0)) {
        performKeyboardHaptic(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
        previewDelete(count)
    }
}

internal fun KeyboardSurface.cancelEditorGesture() {
    lastLetterReleaseTime = null
    dismissKeyMenu()
    if (emoji || down?.value == "⌫" || down?.value == "Пробел") {
        typingPointer = -1
        cancelTouch()
    }
}

internal fun KeyboardSurface.cancelTouch(keepTrail: Boolean=false, keepReleasedPreview: Boolean=false) {
    if (!keepReleasedPreview) releasedPreview = null
    val hadEmojiPreview = emojiDrag?.target != null
    if (emojiDrag != null) {
        removeCallbacks(scrollDuringEmojiDrag)
        emojiPanel.cancelReorderMotion()
    }
    emojiDrag = null
    emojiScrollDistance = 0f
    emojiScrolling = false
    symbolPopup.dismiss()
    pressSounds.cancel()
    repeatDelete.stop()
    if (deleteDrag.count != null) finishDelete(false)
    if (spaceCursorStarted) finishCursor(true)
    handler.removeCallbacksAndMessages(null)
    if (swiping) swipePreview?.stop(released = keepTrail)
    trace.clear()
    traceOverflow = false
    if (keepTrail) handler.postDelayed(expireTrail, SwipeTrail.MAX_FADE_MILLIS)
    else visualTrail.clear()
    deferredLetterSwipe = false
    literalDrag = false
    adjacentTap = null
    down = null; swiping = false; movedSpace = false; held = false
    spaceAbandoned = false; cursorEnabledForTouch = false; edgeStart = false
    cursorSelecting = false
    trackpadSelectionStarted = false
    spaceSwipeAction = null
    spaceCursorStarted = false
    pendingDelete = false; deleteDrag.reset()
    if (hadEmojiPreview) rebuildKeys() else invalidate()
    overlayHost?.invalidate()
}
