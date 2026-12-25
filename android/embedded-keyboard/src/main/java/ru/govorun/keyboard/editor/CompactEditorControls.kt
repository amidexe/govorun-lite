// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.startManualEdit

internal data class CompactEditorAction(val id: Int?, val label: CharSequence, val icon: Int) {
    fun perform(connection: InputConnection) {
        if (id == null) connection.commitText("\n", 1) else connection.performEditorAction(id)
    }
}

internal fun compactEditorAction(info: EditorInfo?, recording: Boolean = false): CompactEditorAction {
    val newLine = CompactEditorAction(null, "Новая строка", R.drawable.ic_enter)
    if (recording) return newLine
    val options = info?.imeOptions ?: 0
    val action = options and EditorInfo.IME_MASK_ACTION
    if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) {
        if (info != null && !info.actionLabel.isNullOrBlank() && info.actionId != 0) {
            return CompactEditorAction(info.actionId, info.actionLabel, R.drawable.ic_done)
        }
        when (action) {
            EditorInfo.IME_ACTION_SEND -> return CompactEditorAction(action, "Отправить", R.drawable.ic_send)
            EditorInfo.IME_ACTION_DONE -> return CompactEditorAction(action, "Готово", R.drawable.ic_done)
            EditorInfo.IME_ACTION_SEARCH -> return CompactEditorAction(action, "Искать", R.drawable.ic_search)
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS ->
                return CompactEditorAction(action, "Перейти", R.drawable.ic_arrow_forward)
        }
    }
    return newLine
}

internal class CompactEditorKeyGesture(
    private val key: String,
    begin: (() -> HeldDeleteAction?)? = null,
    private val canDrag: () -> Boolean = { false },
    private val previewWords: (Int) -> Unit = {},
    private val finishWords: (Boolean) -> Unit = {},
) : View.OnTouchListener {
    private var downX = 0f
    private var downY = 0f
    private var dragAllowed = false
    private val swipeDelete = WordDeleteDrag()

    var clickingFromTouch = false
        private set
    private var held = false
    private var pressedView: View? = null
    private val repeat = begin?.let {
        BackspaceRepeat(Handler(Looper.getMainLooper()), it) {
            if (!held) pressedView?.let(::keyFeedback)
            held = true
            pressedView?.parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        val outside = event.x < -slop || event.y < -slop || event.x >= view.width + slop || event.y >= view.height + slop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel(view)
                held = false
                downX = event.rawX
                downY = event.rawY
                dragAllowed = canDrag()
                pressedView = view
                view.isPressed = true
                repeat?.start()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedView !== view) return true
                if (!updateDrag(view, event) && outside && !held) {
                    val left = downX - event.rawX
                    if (!dragAllowed || left <= kotlin.math.abs(event.rawY - downY)) cancel(view)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (pressedView !== view) return true
                updateDrag(view, event)
                val count = swipeDelete.count
                val tap = view.isPressed && count == null && !held && !outside
                clear(view)
                if (count != null) finishWords(count > 0)
                if (tap) {
                    keyFeedback(view)
                    clickingFromTouch = true
                    try { view.performClick() } finally { clickingFromTouch = false }
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancel(view)
        }
        return true
    }

    private fun updateDrag(view: View, event: MotionEvent): Boolean {
        if (!dragAllowed || held) return false
        val previous = swipeDelete.count
        val count = swipeDelete.update(downX - event.rawX, event.rawY - downY,
            view.resources.displayMetrics.density) ?: return false
        if (previous == null) {
            repeat?.stop()
            view.parent?.requestDisallowInterceptTouchEvent(true)
            keyFeedback(view)
        }
        if (count != previous) previewWords(count)
        return true
    }

    fun cancel(view: View) {
        val dragging = swipeDelete.count != null
        clear(view)
        if (dragging) finishWords(false)
    }

    private fun keyFeedback(view: View) {
        view.context.playKeyboardKeySound(key)
        view.performKeyboardHaptic()
    }

    private fun clear(view: View) {
        repeat?.stop()
        if (pressedView === view && (held || swipeDelete.count != null)) view.parent?.requestDisallowInterceptTouchEvent(false)
        swipeDelete.reset()
        dragAllowed = false
        pressedView = null
        view.isPressed = false
    }
}

internal fun KeyboardHeader.playedCompactKeySound(key: String) = when (key) {
    "⌫" -> deleteGesture.clickingFromTouch
    "↵" -> enterGesture.clickingFromTouch
    else -> false
}

internal fun KeyboardService.editRecordingField(key: String) {
    if (!voice.canEditRecordingField) return
    val connection = currentInputConnection ?: return
    playKeySound(key)
    if (!backspace.release(connection)) return
    // These are editor operations. Neither key ends a phrase or submits the field.
    val changed = if (key == "↵") connection.commitText("\n", 1) else EditorOps.delete(connection, editorInfo = currentInputEditorInfo)
    if (changed) {
        startManualEdit()
        dictationEditor.reset()
        dictationTarget?.recordEditorEdit(connection)
        revision++
        clearSlate()
    }
}

internal fun KeyboardService.compactEnter() {
    if (voice.active) {
        editRecordingField("↵")
        return
    }
    val ic = currentInputConnection ?: return
    if (!backspace.release(ic)) return
    playKeySound("↵")
    startManualEdit()
    compactEditorAction(currentInputEditorInfo, header.insertingCompactLineBreak).perform(ic)
    editing.clearTypingOffer()
    refreshBar()
}
