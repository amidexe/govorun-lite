// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.performKeyboardHaptic
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.KeyboardTouchPolicy
import ru.govorun.keyboard.ui.activate
import ru.govorun.keyboard.ui.isLetter

private const val SPACE_SWIPE_DISTANCE_DP = 39f

internal fun KeyboardSurface.beginBottomGesture(e: MotionEvent) {
    recentLetterAtDown = false
    val key = down
    val prefs = Appearance.prefs(context)
    if (key?.value == "Пробел" && russian && page == KeyboardPage.LETTERS && !privateField &&
        !numeric && !emoji && !rawKeyEditor) onSpaceDown()
    cursorEnabledForTouch = key?.value == "Пробел" && !numeric && !emoji &&
        KeyboardPreferences.spaceCursorEnabled(prefs)
    spaceSwipeAction = if (key?.value == "Пробел" && !numeric &&
        e.y in (key.rect.top + keyFaceInset(key))..(key.rect.bottom - keyFaceInset(key))) {
        KeyboardTouchPolicy.spaceSwipeAction(visiblePage, emoji, emojiSearching,
            KeyboardPreferences.spaceLanguageSwipeEnabled(prefs))
    } else null
    spaceCursor.reset(e.x, e.y, e.eventTime)
    seamLetter = null
    seamSpace = null
    if (key == null) return
    if (!wordSwipeLayout || !russian || KeyboardGeometry.landscape(resources) ||
        key.rect.bottom < letterBottom || e.y < letterBottom - key.rect.height() * .13f) return
    // Only the gap is ambiguous. A horizontal drift on a visible letter or on
    // a neighbouring control must not turn it into a separator after a recent tap.
    if (!KeyboardTouchPolicy.canEnterSpace(key.value == "Пробел", isLetter(key), e.y, key.rect.bottom, keyFaceInset(key))) return
    val space = if (key.value == "Пробел") key else keys.lastOrNull { it.value == "Пробел" } ?: return
    if (e.x < space.rect.left - touchSlop || e.x > space.rect.right + touchSlop) return
    val top = space.rect.top + keyFaceInset(space)
    recentLetterAtDown = !privateField && suppressGlobe(e.eventTime)
    seamSpace = space
    if (e.y <= top + .5f) {
        seamLetter = if (isLetter(key)) key else keys.firstOrNull {
            isLetter(it) && it.rect.contains(e.x, letterBottom - 1f)
        }
    }
}

internal fun KeyboardSurface.routeBottomDrag(e: MotionEvent) {
    val space = seamSpace ?: return
    if (swiping || movedSpace || held) return
    val dx = e.x - downX
    val dy = e.y - downY
    if (maxOf(abs(dx), abs(dy)) < touchSlop) return
    // A lateral movement may settle a tap but cannot change the key chosen on DOWN.
    if (KeyboardTouchPolicy.settlesBottomTap(
            down === space, seamLetter != null, recentLetterAtDown, dx, dy, touchSlop,
            nearSpace(space, e.x, e.y),
        )) edgeStart = false
}

private fun KeyboardSurface.horizontalSpaceRelease(key: KeyArea, x: Float, y: Float): Boolean {
    if (rawKeyEditor || !(cursorEnabledForTouch || spaceSwipeAction != null) || !nearSpace(key, x, y)) return false
    val dx = x - downX
    if (!recentLetterAtDown && abs(dx) >= spaceSwipeDistance()) return false
    return abs(y - downY) <= touchSlop || SpaceCursorGesture.isHorizontal(dx, y - downY)
}

internal fun KeyboardSurface.canRollSpaceWithDrift(key: KeyArea, x: Float, y: Float, elapsed: Long): Boolean =
    recentLetterAtDown && !movedSpace && elapsed < SpaceCursorGesture.HOLD_DELAY_MS &&
        horizontalSpaceRelease(key, x, y) && spaceSwipe(key, x, y, elapsed) == null

internal fun KeyboardSurface.canReleaseTap(key: KeyArea, e: MotionEvent): Boolean {
    if (key.value != "Пробел" || numeric) return !spaceAbandoned
    val heldSpace = cursorEnabledForTouch && e.eventTime - e.downTime >= SpaceCursorGesture.HOLD_DELAY_MS && spaceCursor.hold()
    if (heldSpace) return false
    if (page != KeyboardPage.LETTERS && !emoji) return spaceTap(key, e.x, e.y)
    if (page == KeyboardPage.NUMBER_PAD) return !spaceAbandoned
    return (!spaceAbandoned && spaceTap(key, e.x, e.y)) || horizontalSpaceRelease(key, e.x, e.y)
}

internal fun KeyboardSurface.spaceEntryDistance(): Float {
    val space = seamSpace ?: return rowHeight * .55f
    val drawnTop = space.rect.top + keyFaceInset(space)
    return minOf(rowHeight * .55f, maxOf(touchSlop, downY - drawnTop + touchSlop))
}

internal fun KeyboardSurface.moveOnSpace(e: MotionEvent) {
    val key = down ?: return
    fun note(x: Float, y: Float, time: Long) {
        if (wordSwipeLayout && !spaceTap(key, x, y)) spaceAbandoned = true
        spaceCursor.noteMotion(x, y, x - downX, y - downY, time - e.downTime, touchSlop)
    }
    // History decides whether movement started before the hold.
    for (i in 0 until e.historySize) {
        note(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i))
    }
    note(e.x, e.y, e.eventTime)
    if (!spaceCursor.holding && spaceCursorStarted) {
        finishCursor(true)
        spaceCursorStarted = false
    }
    if (!cursorEnabledForTouch || e.eventTime - e.downTime < SpaceCursorGesture.HOLD_DELAY_MS) return
    val alreadyActive = spaceCursorStarted
    if (!activateSpaceCursor()) return
    // A delayed MOVE can enter the trackpad and move the cursor in the same event.
    // Always apply the movement, without stacking a selection tick on the entry cue.
    val steps = spaceCursor.historySteps(e.historySize, e.downTime, e::getHistoricalEventTime,
        e::getHistoricalX, e::getHistoricalY) + spaceCursor.move(e.x, e.y, e.eventTime)
    if (steps != 0) {
        movedSpace = true
        stepCursor(steps)
        if (alreadyActive && spaceCursor.canTick(e.eventTime)) performKeyboardHaptic(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
    }
}

internal fun KeyboardSurface.spaceSwipe(key: KeyArea, e: MotionEvent): String? =
    spaceSwipe(key, e.x, e.y, e.eventTime - e.downTime)

private fun KeyboardSurface.spaceSwipe(key: KeyArea, x: Float, y: Float, elapsed: Long): String? {
    val action = spaceSwipeAction ?: return null
    val dx = x - downX
    val dy = y - downY
    if (y < key.rect.top - touchSlop || abs(dx) < spaceSwipeDistance() || abs(dy) > abs(dx) / 2f) return null
    return action.takeIf { spaceCursor.acceptsSwipe(elapsed) }
}

private fun KeyboardSurface.spaceSwipeDistance(): Float = maxOf(2 * touchSlop, SPACE_SWIPE_DISTANCE_DP * d)

internal fun KeyboardSurface.nearSpace(key: KeyArea, x: Float, y: Float): Boolean =
    (key === down && hypot(x - downX, y - downY) < touchSlop) ||
        (x >= key.rect.left - touchSlop && x < key.rect.right + touchSlop &&
            y >= key.rect.top - touchSlop && y < key.rect.bottom + touchSlop)

internal fun KeyboardSurface.spaceTap(key: KeyArea, x: Float, y: Float): Boolean =
    KeyboardTouchPolicy.isSpaceTap(nearSpace(key, x, y), x - downX, y - downY, d, touchSlop)

private fun KeyboardSurface.letterBesideDelete(key: KeyArea, x: Float, y: Float): KeyArea? {
    if (key.value != "⌫" || !wordSwipeLayout || privateField ||
        hypot(x - downX, y - downY) > touchSlop) return null
    val left = key.rect.left
    val letter = keys.firstOrNull { isLetter(it) && it.rect.contains(left - 1f, key.rect.centerY()) } ?: return null
    if (russian) {
        // On short taps the landing point decides, even if the finger lifts across the edge.
        val previous = lastLetterTapTime() ?: return null
        val fast = typingDownTime - previous in 0L until 300L
        val overlap = letter.rect.width() * if (fast) 5f / 16f else 1f / 8f
        if (downX < left || downX >= left + overlap) return null
    } else {
        val edge = left..(left + letter.rect.width() * .10f)
        if (downX !in edge || x !in edge || !key.rect.contains(x, y)) return null
    }
    return letter.takeIf { preferredBoundaryKey(it.value.single()) == it.value.single() }
}

internal fun KeyboardSurface.activateTap(pressed: KeyArea, x: Float, y: Float, time: Long) {
    val key = adjacentTap ?: letterBesideDelete(pressed, x, y) ?: pressed
    if (key.value == "Язык" && wordSwipeLayout && suppressGlobe(typingDownTime) &&
        !KeyboardTouchPolicy.directLanguageTap(key, downX, downY, x, y, touchSlop)) return
    lastLetterReleaseTime = time.takeIf { isLetter(key) }
    if ((!russian || wordSwipeLayout) && !privateField && isLetter(key)) {
        val edge = key.rect.width() * .18f
        val distance = minOf(downX - key.rect.left, key.rect.right - downX)
        if (adjacentTap != null) {
            tapNeighbor = pressed.value.single()
        } else if (distance in 0f..edge) {
            val across = if (downX < key.rect.centerX()) key.rect.left - 1 else key.rect.right + 1
            val neighbor = keys.firstOrNull { it !== key && it.rect.contains(across, downY) && isLetter(it) }
            tapNeighbor = neighbor?.value?.single()
        }
        typingTapTime = typingDownTime
        tapOptions = keys.mapNotNull { area ->
            if (!isLetter(area)) return@mapNotNull null
            val dx = (downX - area.rect.centerX()) / key.rect.width()
            val dy = (downY - area.rect.centerY()) / key.rect.height()
            val distance = dx * dx + dy * dy
            if (distance <= 1.21f) TypedLexicon.TapOption(area.value.single(), distance) else null
        }
    }
    if (key.value == "Пробел" && !privateField) typingTapTime = typingDownTime
    try { activate(key.value) } finally {
        tapNeighbor = null
        typingTapTime = null
        tapOptions = emptyList()
    }
}
