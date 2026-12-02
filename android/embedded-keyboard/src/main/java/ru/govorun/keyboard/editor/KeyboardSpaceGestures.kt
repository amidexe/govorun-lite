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
import ru.govorun.keyboard.spaceCursorEnabled
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.ui.activate
import ru.govorun.keyboard.ui.isLetter
import ru.govorun.keyboard.ui.normalized

internal fun KeyboardSurface.holdSpaceLanguage() {
    if (emojiKey) action("Язык")
    else context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showInputMethodPicker()
}

internal fun KeyboardSurface.beginBottomGesture(e: MotionEvent) {
    recentLetterAtDown = false
    cursorEnabledForTouch = down?.value == "Пробел" && !numeric && Appearance.prefs(context).spaceCursorEnabled()
    spaceCursor.reset()
    spaceTraceCeiling = Float.POSITIVE_INFINITY
    seamLetter = null
    seamSpace = null
    val key = down ?: return
    if (!wordSwipeLayout || !russian || KeyboardGeometry.landscape(resources) ||
        key.rect.bottom < letterBottom || e.y < letterBottom - key.rect.height() * .13f) return
    val space = if (key.value == "Пробел") key else keys.lastOrNull { it.value == "Пробел" } ?: return
    if (e.x < space.rect.left - touchSlop || e.x > space.rect.right + touchSlop) return
    val top = space.rect.top + KeyboardGeometry.verticalInset(d, resources)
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
    val horizontal = SpaceCursorGesture.isHorizontal(dx, dy)
    if (down === space && cursorEnabledForTouch && !recentLetterAtDown && !horizontal &&
        abs(dx) >= spaceCursor.cellPixels && e.y >= letterBottom && acceptsWordSwipes) {
        val letter = keys.firstOrNull { isLetter(it) && it.rect.contains(downX, letterBottom - 1f) } ?: return
        // A diagonal stroke over the bottom row enters the word decoder. Keep its
        // off-row samples on the last letter row while the visible trail follows the finger.
        spaceTraceCeiling = letter.rect.centerY()
        trace.clear()
        trace.add(normalized(downX, minOf(downY, spaceTraceCeiling), e.downTime))
        edgeStart = true
        swiping = true
        handler.removeCallbacksAndMessages(null)
        return
    }
    // A horizontal slide immediately after typing still finishes the separator.
    if (recentLetterAtDown && horizontal && nearSpace(space, e.x, e.y)) {
        down = space
        edgeStart = true
    } else if (down !== space && seamLetter != null && (dy < -touchSlop || !recentLetterAtDown && abs(dx) >= 2 * abs(dy))) {
        down = seamLetter
        edgeStart = false
    }
}

private fun KeyboardSurface.horizontalSpaceRelease(key: KeyArea, x: Float, y: Float): Boolean {
    if (!cursorEnabledForTouch || spaceCursorBlocked || !nearSpace(key, x, y)) return false
    return abs(y - downY) <= touchSlop || SpaceCursorGesture.isHorizontal(x - downX, y - downY)
}

internal fun KeyboardSurface.canReleaseTap(key: KeyArea, e: MotionEvent): Boolean =
    if (key.value == "Пробел" && !numeric && page != KeyboardPage.NUMBER_PAD) {
        !spaceAbandoned && spaceTap(key, e.x, e.y) || horizontalSpaceRelease(key, e.x, e.y)
    } else !spaceAbandoned

internal fun KeyboardSurface.spaceEntryDistance(): Float {
    val space = seamSpace ?: return rowHeight * .55f
    val drawnTop = space.rect.top + KeyboardGeometry.verticalInset(d, resources)
    return minOf(rowHeight * .55f, maxOf(touchSlop, downY - drawnTop + touchSlop))
}

internal fun KeyboardSurface.moveOnSpace(e: MotionEvent) {
    val wasBlocked = spaceCursorBlocked
    var pending = 0
    fun sample(x: Float, y: Float, time: Long) {
        val steps = moveSpaceSample(x, y, time, e.downTime)
        if (steps == 0) return
        if (pending != 0 && (pending < 0) != (steps < 0)) {
            cursor(pending)
            pending = 0
        }
        pending += steps
    }
    for (i in 0 until e.historySize) {
        sample(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i))
    }
    sample(e.x, e.y, e.eventTime)
    if (spaceCursorBlocked) {
        if (!wasBlocked && movedSpace) finishCursor(true)
    } else if (pending != 0) {
        cursor(pending)
    }
}

private fun KeyboardSurface.moveSpaceSample(x: Float, y: Float, time: Long, downTime: Long): Int {
    val key = down ?: return 0
    val dx = x - downX
    if ((wordSwipeLayout && !spaceTap(key, x, y)) || abs(dx) >= spaceCursor.cellPixels) spaceAbandoned = true
    if (spaceCursorBlocked || !cursorEnabledForTouch) return 0
    val spaceTop = key.rect.top + KeyboardGeometry.verticalInset(d, resources)
    if (spaceCursor.aboveTrackingArea(y, spaceTop, movedSpace)) {
        spaceCursorBlocked = true
        spaceAbandoned = true
        return 0
    }
    if (!movedSpace) {
        if (spaceFollowsLetter || time - downTime < SpaceCursorGesture.START_DELAY_MS || abs(dx) < spaceCursor.cellPixels) return 0
        movedSpace = true
        handler.removeCallbacks(alternate)
    }
    return spaceCursor.move(dx, time)
}

internal fun KeyboardSurface.nearSpace(key: KeyArea, x: Float, y: Float): Boolean =
    (key === down && hypot(x - downX, y - downY) < touchSlop) ||
        (x >= key.rect.left - touchSlop && x < key.rect.right + touchSlop &&
            y >= key.rect.top - touchSlop && y < key.rect.bottom + touchSlop)

internal fun KeyboardSurface.spaceTap(key: KeyArea, x: Float, y: Float): Boolean =
    nearSpace(key, x, y) && hypot(x - downX, y - downY) < max(19 * d, 2 * touchSlop)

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
    val key = letterBesideDelete(pressed, x, y) ?: pressed
    if (key.value == "Язык" && wordSwipeLayout && suppressGlobe(typingDownTime)) return
    lastLetterReleaseTime = time.takeIf { isLetter(key) }
    if ((!russian || wordSwipeLayout) && !privateField && isLetter(key)) {
        val edge = key.rect.width() * .18f
        val distance = minOf(downX - key.rect.left, key.rect.right - downX)
        if (distance in 0f..edge) {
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

private fun KeyboardSurface.bottomRowHit(nominal: KeyArea, x: Float, y: Float): KeyArea {
    if (!wordSwipeLayout || nominal.rect.bottom < letterBottom ||
        KeyboardGeometry.landscape(resources)) return nominal
    // Centers of letter keys and of Space never need a language-model query.
    if (nominal.rect.top < letterBottom && y < letterBottom - nominal.rect.height() * .16f ||
        nominal.value == "Пробел" && y > nominal.rect.centerY() - nominal.rect.height() * .15f) return nominal
    val space = keys.lastOrNull { it.value == "Пробел" } ?: return nominal
    val rect = space.rect
    if (y >= rect.bottom) return nominal
    val below = if (nominal.rect.top == rect.top) nominal else
        keys.lastOrNull { it.rect.contains(x, rect.centerY()) } ?: return nominal
    val letter = keys.firstOrNull { isLetter(it) && it.rect.contains(x, rect.top - 1f) } ?: return nominal
    val letterWidth = letter.rect.width()
    val row = letter.rect.height()
    val inset = KeyboardGeometry.verticalInset(d, resources)
    val top = ceil(rect.top + inset)
    val globe = below.value == "Язык"
    val lowerTop = if (globe) ceil(rect.top + 1.1f * inset) else top
    val left = rect.left
    val right = ceil(rect.right)
    val side = (letterWidth * .12f).roundToInt()
    val inSpace = x >= left && x <= right
    // In the English letter/Space overlap, use the row seam as the neutral hit target.
    if (!russian && inSpace) {
        val seam = floor(rect.top)
        val band = row * .08f
        if (y < seam - band) return letter
        if (y >= seam + band) return space
        val character = letter.value.single()
        val bias = if (privateField) 0f else englishSpaceBias(character)
        val edge = seam + band * bias
        return if (y < edge) letter else space
    }
    if (x < left - side && !globe || x > right + letterWidth * .42f) {
        // The bottom-row rectangles extend into the gap above their drawn caps.
        // Keep that strip with its letter all the way across the neighbouring key.
        return if (y < top) letter else nominal
    }
    val raised = (rect.top + inset).roundToInt() - row * .10f
    // Subpixel location of the drawn row is retained when its active edge is rasterized.
    val descent = (rect.top + 1.1f * inset + row * .10f).roundToInt() -
        (rect.top + 1.1f * inset).roundToInt()
    val lowerLimit = lowerTop + descent
    if (y < raised) return letter
    if (inSpace && y >= lowerLimit) return space
    if (x < left - side && y >= lowerLimit) return below
    val character = letter.value.single()
    val choice = if (privateField) null else preferredBoundaryKey(character)
    if (choice == character && inSpace && y < rect.top + row * .10f) return letter
    if (choice != ' ') {
        return if (y < lowerTop) letter else if (inSpace) space else below
    }
    // In the space/globe corner the letter-to-space boundary slopes down to the globe.
    // Opposite it, Space can win above the punctuation key without stealing its center.
    val inBed = x >= left - side && x <= right + side
    if (y >= lowerLimit) return if (inBed) space else below
    if (x < left - side) return letter
    val slope = row / letterWidth
    val leftFraction = ((x - (left - side)) / (1.5f * side.coerceAtLeast(1))).coerceIn(0f, 1f)
    val fromGlobe = lowerLimit - (lowerLimit - raised) * leftFraction
    val fromPeriod = raised + maxOf(0f, x - right - letterWidth * .28f) * slope
    if (x > right + letterWidth * .40f) return if (y < top) letter else below
    return if (y >= maxOf(raised, fromGlobe, fromPeriod)) space else letter
}

internal fun KeyboardSurface.hitKey(x: Float, touchY: Float): KeyArea? {
    // The strip and the keyboard are adjacent Android views. Inside the keyboard the
    // space above the first row belongs to its keys, including the optional number row.
    val y = if (touchY >= 0f && wordSwipeLayout) maxOf(touchY, keys.firstOrNull()?.rect?.top ?: 0f) else touchY
    keys.firstOrNull { it.rect.contains(x, y) }?.let { return bottomRowHit(it, x, y) }
    if (emoji) return null
    if (wordSwipeLayout) keys.firstOrNull {
        it.value == "Пробел" && x >= it.rect.left && x < it.rect.right &&
            y >= it.rect.bottom && y < it.rect.bottom + touchSlop
    }?.let { return it }
    return keys.firstOrNull { key ->
        y >= key.rect.top && y < key.rect.bottom &&
            x >= key.rect.left - touchSlop && x < key.rect.right + touchSlop
    }
}
