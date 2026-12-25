// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.view.*
import android.view.View.VISIBLE
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.*
import com.product.ui.BirdPress
import kotlin.math.abs
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.KeyboardHeader.CompactDrop
import ru.govorun.keyboard.RecordingMotion
import ru.govorun.keyboard.VoicePhase

internal fun KeyboardHeader.isExpandSwipe(
    event: MotionEvent, distance: Float = gestureDistance,
): Boolean {
    val start = expandDown ?: return false
    if (!compactMode || !canSwipeLayout || event.pointerCount != 1) return false
    val sideways = abs(event.x - start.x)
    val travel = start.y - event.y
    // A horizontal start belongs to the control under the finger until release.
    if (sideways > touchSlop && sideways >= abs(travel)) {
        expandDown = null
        return false
    }
    return travel > distance && travel > sideways * 1.2f
}

internal fun KeyboardHeader.modeActionId() = if (compactMode) AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND.id
    else AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE.id

private fun KeyboardHeader.horizontalCenter(view: View) = view.left + view.width / 2f

internal fun KeyboardHeader.cancelDragDistance() =
    if (dockedCompact) horizontalCenter(microphone) - horizontalCenter(cancelButton)
    else RecordingMotion.cancelDistance(width, u)

private fun KeyboardHeader.compactBirdOffset(dx: Float): Float =
    RecordingMotion.birdOffset(dx, birdOffsetOnDown, cancelDragDistance().coerceAtLeast(0f),
        touchSlop.toFloat(), birdOnLeft = false, awayLimit = 0f)

private fun KeyboardHeader.compactDropAt(offset: Float, dx: Float, dy: Float): CompactDrop? {
    val center = horizontalCenter(microphone) + offset
    return when {
        center <= cancelButton.right && RecordingMotion.isSwipeFromBird(dx, dy, 0f, birdOnLeft = false) ->
            CompactDrop.DISCARD
        else -> null
    }
}

internal fun KeyboardHeader.canFoldFromBird() =
    !compactMode && (!active || canConfirm()) && !press.holding && canSwipeLayout

private fun KeyboardHeader.trackBirdFold(dx: Float, dy: Float, rawX: Float, rawY: Float) {
    val sideways = abs(dx)
    if (!canFoldFromBird() || furthestBirdDown - dy > touchSlop ||
        sideways > touchSlop && sideways >= dy
    ) {
        foldingFromBird = false
        return
    }
    if (dy > 1.5f * sideways && press.move(rawX, rawY)) {
        // A downward pull owns this contact. Keep a tap-started recording running
        // and leave horizontal cancellation to gestures that started sideways.
        touchHold = false
        downOnBird = false
        timer.removeCallbacks(hold)
        setBirdPressed(false)
        discardPreparedVoice()
    }
    furthestBirdDown = maxOf(furthestBirdDown, dy)
}

internal fun KeyboardHeader.cancelDictationSwipe() {
    downOnBird = false
    if (dictationSelected) {
        dictationSelected = false
        previewDictation(false)
    }
}

// Use the same threshold on move and release, including a flick with no intermediate move.
private fun KeyboardHeader.trackDictationSwipe(dx: Float, dy: Float) {
    val select = downOnBird && !touchHold && press.dragging &&
        canSwipeDictation() && RecordingMotion.isSwipeFromBird(dx, dy, gestureDistance, swipeFromLeft)
    if (select == dictationSelected) return
    dictationSelected = select
    if (!previewDictation(select)) cancelDictationSwipe()
}

internal fun KeyboardHeader.trackBirdTouch(rawX: Float, rawY: Float) {
    val previousX = previousBirdTouchX - downX
    previousBirdTouchX = rawX
    val dx = rawX - downX
    val dy = rawY - downY
    if (foldingFromBird) trackBirdFold(dx, dy, rawX, rawY)
    if (touchHold && canConfirm()) {
        press.move(rawX, rawY)
        if (floating || !panelGesturesOnDown) return
        val distance = cancelDragDistance()
        if (dockedCompact) {
            val offset = compactBirdOffset(dx)
            compactDrop = compactDropAt(offset, dx, dy)
            val left = (horizontalCenter(microphone) - cancelButton.right).coerceAtLeast(0f)
            moveBird(offset.coerceIn(-left, 0f))
            updateVoiceControls()
            return
        }
        moveBird(RecordingMotion.birdOffset(dx, birdOffsetOnDown, distance, touchSlop.toFloat(), swipeFromLeft))
        if (abs(dx) > touchSlop &&
            RecordingMotion.crossesCancelThreshold(previousX, dx, dy, distance, swipeFromLeft)) {
            expandDown = null
            clearVoiceTouch()
            cancelRecording()
            discardPreparedVoice()
        } else {
            updateVoiceControls()
        }
    } else if (!touchHold) {
        // Once the finger is deliberately moving inward, a slow drag must not start recording.
        val inward = downOnBird && RecordingMotion.isSwipeFromBird(dx, dy, 0f, swipeFromLeft)
        if ((inward || maxOf(abs(dx), abs(dy)) > gestureDistance) && press.move(rawX, rawY)) {
            setBirdPressed(false)
            timer.removeCallbacks(hold)
            discardPreparedVoice()
        }
        trackDictationSwipe(dx, dy)
    }
}

internal fun KeyboardHeader.stopBirdReturn() {
    birdReturn?.cancel()
    birdReturn = null
}

internal fun KeyboardHeader.returnBird(horizontalVelocity: Float = 0f) {
    if (birdReturn != null || birdFailure?.isRunning == true) return
    val start = bird.view.translationX
    if (start == 0f) return
    if (abs(start) <= .5f || !isAttachedToWindow || !isShown || !ValueAnimator.areAnimatorsEnabled()) {
        moveBird(0f)
        return
    }
    val velocity = RecordingMotion.returnVelocity(start, horizontalVelocity)
    val durationNanos = birdReturnSpring.getDurationNanos(start, 0f, velocity)
    val animation = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = (durationNanos + 999_999L) / 1_000_000L
        interpolator = LinearInterpolator()
        addUpdateListener {
            val fraction = it.animatedFraction
            val offset = if (fraction < 1f) {
                birdReturnSpring.getValueFromNanos((fraction * durationNanos).toLong(), start, 0f, velocity)
            } else {
                birdReturn = null
                0f
            }
            moveBird(offset)
            updateCancelCue()
        }
    }
    birdReturn = animation
    animation.start()
}

internal fun KeyboardHeader.finishVoiceTouch(release: MotionEvent? = null) {
    val owner = voiceTouchOwner ?: return
    val rawX = release?.let { it.getRawX(it.actionIndex) } ?: downX
    val rawY = release?.let { it.getRawY(it.actionIndex) } ?: downY
    val dx = rawX - downX
    val dy = rawY - downY
    val dragged = press.dragging
    val fold = release?.actionMasked == MotionEvent.ACTION_UP && dragged && foldingFromBird && canFoldFromBird() &&
        dy >= 2 * rowHeight && dy > 2f * abs(dx) && furthestBirdDown - dy <= touchSlop
    if (maxOf(abs(dx), abs(dy)) > gestureDistance) press.move(rawX, rawY)
    val velocity = if (release != null) {
        voiceVelocity?.let { tracker ->
            tracker.addMovement(release)
            tracker.computeCurrentVelocity(1_000)
            tracker.getXVelocity(voicePointerId)
        } ?: 0f
    } else 0f
    val target = if (release != null && panelGesturesOnDown && !floating && dockedCompact && touchHold && canConfirm())
        compactDropAt(compactBirdOffset(dx), dx, dy) else null
    if (release == null || fold || target != null) cancelDictationSwipe() else trackDictationSwipe(dx, dy)
    val deleteSelection = dictationSelected
    dictationSelected = false
    downOnBird = false
    val result = clearVoiceTouch()
    if (target == null) returnBird(velocity)
    when {
        target == CompactDrop.DISCARD -> cancelRecording()
        // Android can abort a pointer stream after the microphone already captured audio.
        result == BirdPress.Result.HOLD && canConfirm() -> finishRecording()
        fold -> compact()
        release != null && result == BirdPress.Result.TAP -> owner.performClick()
        deleteSelection -> deleteDictation()
    }
    discardPreparedVoice()
}

private fun KeyboardHeader.clearVoiceTouch(): BirdPress.Result {
    voiceVelocity?.recycle()
    voiceVelocity = null
    voiceTouchOwner = null
    voicePointerId = -1
    foldingFromBird = false
    touchHold = false
    compactDrop = null
    setBirdPressed(false)
    timer.removeCallbacks(hold)
    return press.finish()
}

internal fun KeyboardHeader.cancelRecording() {
    if (!canConfirm() && phase != VoicePhase.PROCESSING) return
    stopBirdReturn()
    recordingBar.cancel(bird.displayedInk)
    moveBird(0f)
    cancelVoice()
    updateVoiceControls()
}
