package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.govorun.lite.overlay.BubbleView
import com.govorun.lite.util.Prefs
import com.product.ui.BirdPress
import kotlin.math.roundToInt

/** Pointer gestures for the fixed surface; accessibility actions live in [BubbleInputView]. */
internal class BubbleGestureHandler(
    private val service: AccessibilityService,
    private val windowManager: WindowManager,
    private val callbacks: BubbleOverlayController.Callbacks,
    private val snapToEdge: () -> Unit,
) {
    @SuppressLint("ClickableViewAccessibility")
    fun install(
        input: View,
        control: BubbleView,
        inputParams: WindowManager.LayoutParams,
        visualParams: WindowManager.LayoutParams,
    ) {
        val windowOrigin = IntArray(2)
        val density = service.resources.displayMetrics.density
        input.setOnTouchListener(object : View.OnTouchListener {
            private val limits = Rect()
            private val origin = IntArray(2)
            private var startX = 0f
            private var startY = 0f
            private var dx = 0
            private var dy = 0
            private var moved = false
            private var startsLeft = false
            private var initialX = 0
            private var initialY = 0
            private val press = BirdPress(density)
            private var pressedAction = BubbleView.Action.NONE
            private var holdReleased = false
            private val holdHandler = Handler(Looper.getMainLooper())
            private val holdRunnable = Runnable {
                if (!input.isAttachedToWindow || !input.isShown) {
                    press.finish()
                    callbacks.onPointerCancel()
                    return@Runnable
                }
                // A finger trembles a few dp while it holds: only a drag (past DRAG_THRESHOLD_DP, cancelled in
                // ACTION_MOVE) is not a hold. A 5 dp limit here turned every other hold into a tap.
                if (press.hold()) callbacks.onHoldStart()
            }

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) holdReleased = false
                if (holdReleased || control.isProcessing()) return true
                if (press.holding && event.pointerCount > 1) {
                    val index = event.actionIndex
                    if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && index == 0) {
                        press.finish()
                        finishHold(action(event, index))
                        callbacks.onPointerCancel()
                        holdReleased = true
                    }
                    if (event.actionMasked != MotionEvent.ACTION_CANCEL) return true
                }
                if (control.isConfirmationRecording() ||
                    control.currentPresentation() == BubbleView.Presentation.HOLD_RECORDING && !press.holding)
                    return handleConfirmation(event)

                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = inputParams.x
                        initialY = inputParams.y
                        startX = event.rawX
                        startY = event.rawY
                        input.getLocationOnScreen(origin)
                        limits.set(windowManager.currentWindowMetrics.bounds)
                        val bars = windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                            android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout(),
                        )
                        limits.set(limits.left + bars.left, limits.top + bars.top,
                            limits.right - bars.right, limits.bottom - bars.bottom)
                        startsLeft = Gravity.getAbsoluteGravity(inputParams.gravity, input.layoutDirection) and
                            Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.LEFT
                        moved = false
                        press.down(event.rawX, event.rawY)
                        callbacks.onPointerDown()
                        holdHandler.postDelayed(holdRunnable, BirdPress.HOLD_DELAY_MS)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (press.move(event.rawX, event.rawY)) {
                            callbacks.onPointerCancel()
                            holdHandler.removeCallbacks(holdRunnable)
                        }
                        if (press.holding) control.highlightRecordingAction(action(event))
                        if (press.dragging && !Prefs.isBubblePositionLocked(service)) {
                            dx = (event.rawX - startX).roundToInt().coerceIn(
                                limits.left - origin[0], maxOf(limits.left, limits.right - input.width) - origin[0],
                            )
                            dy = (event.rawY - startY).roundToInt().coerceIn(
                                limits.top - origin[1], maxOf(limits.top, limits.bottom - input.height) - origin[1],
                            )
                            moved = true
                            place(initialX + if (startsLeft) dx else -dx, initialY + dy)
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        holdHandler.removeCallbacks(holdRunnable)
                        when (press.finish()) {
                            BirdPress.Result.DRAG -> finishDrag(commit = true)
                            BirdPress.Result.HOLD -> finishHold(action(event))
                            BirdPress.Result.TAP -> callbacks.onTap()
                            BirdPress.Result.NONE -> Unit
                        }
                        callbacks.onPointerCancel()
                        control.highlightRecordingAction(BubbleView.Action.NONE)
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        control.highlightRecordingAction(BubbleView.Action.NONE)
                        callbacks.onPointerCancel()
                        holdHandler.removeCallbacks(holdRunnable)
                        when (press.finish()) {
                            BirdPress.Result.HOLD -> callbacks.onHoldStop(silent = true)
                            BirdPress.Result.DRAG -> finishDrag(commit = false)
                            else -> Unit
                        }
                    }
                    else -> return false
                }
                return true
            }

            private fun place(x: Int, y: Int) {
                inputParams.x = x
                inputParams.y = y
                visualParams.x = x
                visualParams.y = y
                runCatching { windowManager.updateViewLayout(input, inputParams) }
                runCatching { windowManager.updateViewLayout(control, visualParams) }
            }

            private fun finishDrag(commit: Boolean) {
                if (!moved) return
                if (!commit || Prefs.isBubblePositionLocked(service)) {
                    place(initialX, initialY)
                    return
                }
                val left = origin[0] + dx + input.width / 2 < limits.centerX()
                if (left != startsLeft) {
                    Prefs.setBubbleSide(service, if (left) Prefs.BUBBLE_SIDE_LEFT else Prefs.BUBBLE_SIDE_RIGHT)
                }
                Prefs.setBubbleY(service, inputParams.y)
                snapToEdge()
            }

            private fun finishHold(released: BubbleView.Action) {
                if (released == BubbleView.Action.CANCEL) callbacks.onCancel()
                else callbacks.onHoldStop(silent = false)
                control.highlightRecordingAction(BubbleView.Action.NONE)
            }

            private fun action(event: MotionEvent, index: Int = 0): BubbleView.Action {
                control.getLocationOnScreen(windowOrigin)
                return control.actionAt(event.getRawX(index) - windowOrigin[0], event.getRawY(index) - windowOrigin[1])
            }

            private fun handleConfirmation(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressedAction = action(event)
                        control.highlightRecordingAction(pressedAction)
                    }
                    MotionEvent.ACTION_MOVE -> if (pressedAction == BubbleView.Action.CONFIRM) {
                        control.highlightRecordingAction(action(event))
                    }
                    MotionEvent.ACTION_UP -> {
                        val released = action(event)
                        if (pressedAction == BubbleView.Action.CONFIRM || pressedAction == released) {
                            when (released) {
                                BubbleView.Action.CONFIRM -> callbacks.onConfirm()
                                BubbleView.Action.CANCEL -> callbacks.onCancel()
                                BubbleView.Action.NONE -> Unit
                            }
                        }
                        pressedAction = BubbleView.Action.NONE
                        control.highlightRecordingAction(BubbleView.Action.NONE)
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        pressedAction = BubbleView.Action.NONE
                        control.highlightRecordingAction(BubbleView.Action.NONE)
                    }
                }
                return true
            }
        })
    }
}
