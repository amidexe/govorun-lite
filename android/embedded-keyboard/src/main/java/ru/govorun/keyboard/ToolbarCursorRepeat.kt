// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/** Leave the initial drag to the scrollable toolbar. A tap commits only on release. */
internal class ToolbarCursorRepeat(
    private val move: (String) -> Unit,
    private val moves: ToolbarCaretMoves,
) : Runnable {
    private var active: View? = null
    private var direction = ""
    private var repeating = false

    fun bind(button: View, key: String) {
        val slop = ViewConfiguration.get(button.context).scaledTouchSlop
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancel()
                    active = view
                    direction = key
                    view.isPressed = true
                    view.postDelayed(this, 400L)
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (active === view) {
                    if (event.x < -slop || event.x >= view.width + slop ||
                        event.y < -slop || event.y >= view.height + slop) {
                        cancel()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val tap = !repeating
                        cancel()
                        if (tap) view.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancel()
            }
            true
        }
    }

    override fun run() {
        val view = active ?: return
        if (!view.isShown || !view.isEnabled || !view.isPressed || view.windowVisibility != View.VISIBLE) {
            return cancel()
        }
        repeating = true
        move(direction)
        if (active === view) view.postDelayed(this, 50L)
    }

    fun cancel() {
        val view = active ?: return
        active = null
        if (repeating) moves.finishRepeat()
        repeating = false
        view.removeCallbacks(this)
        view.isPressed = false
    }
}
