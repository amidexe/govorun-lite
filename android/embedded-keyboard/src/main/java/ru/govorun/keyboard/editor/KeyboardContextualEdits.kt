// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.drawable.Animatable
import android.view.View
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.R

internal fun keyboardTextEditIcon(selfHosted: Boolean) = if (selfHosted)
    com.product.ui.R.drawable.ic_keyboard_text_own else com.product.ui.R.drawable.ic_keyboard_text_official

internal enum class KeyboardContextualEdit { NONE, TYPED, SELECTED, WORKING, UNDO, REDO }

internal class KeyboardEditIcon(
    context: Context,
    private val label: String = context.getString(R.string.keyboard_improve),
    private val icon: Int = com.product.ui.R.drawable.ic_keyboard_text_official,
    click: () -> Unit,
) {
    val view = KeyboardIcons.actionButton(context, icon, label, click)
    private var preview: ((View) -> Unit)? = null
    private var previewEnabled = false

    fun onHold(open: (View) -> Unit) {
        preview = open
    }

    private fun enablePreview(enabled: Boolean) {
        val open = preview ?: return
        if (previewEnabled == enabled) return
        previewEnabled = enabled
        val action = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK
        if (enabled) {
            view.setOnLongClickListener {
                if (!it.isEnabled || !it.isShown) return@setOnLongClickListener false
                open(it)
                true
            }
            androidx.core.view.ViewCompat.replaceAccessibilityAction(view, action,
                view.context.getString(R.string.keyboard_select_for_style)) { button, _ -> button.performLongClick() }
        } else {
            view.setOnLongClickListener(null)
            view.isLongClickable = false
            androidx.core.view.ViewCompat.removeAccessibilityAction(view, action.id)
        }
    }

    private val progress by lazy {
        requireNotNull(context.getDrawable(R.drawable.ic_keyboard_progress)).mutate()
    }
    private var showingProgress = false
    private var shownIcon = icon

    fun render(enabled: Boolean, busy: Boolean = false, history: KeyboardContextualEdit = KeyboardContextualEdit.NONE,
               readyIcon: Int = icon, muted: Boolean = false,
               labelOverride: String? = null) {
        val nextIcon = when (history) {
            KeyboardContextualEdit.UNDO -> R.drawable.ic_restore_dictation
            KeyboardContextualEdit.REDO -> R.drawable.ic_redo_text_edit
            else -> readyIcon
        }
        if (showingProgress != busy || shownIcon != nextIcon) {
            (view.drawable as? Animatable)?.stop()
            if (busy) {
                view.setImageDrawable(progress)
                (progress as? Animatable)?.start()
            } else view.setImageResource(nextIcon)
            showingProgress = busy
            shownIcon = nextIcon
        }
        val description = when {
            busy -> view.context.getString(R.string.keyboard_improve_busy)
            history == KeyboardContextualEdit.UNDO -> view.context.getString(R.string.keyboard_proofread_undo)
            history == KeyboardContextualEdit.REDO -> view.context.getString(R.string.keyboard_proofread_redo)
            else -> labelOverride ?: label
        }
        if (view.contentDescription != description) view.contentDescription = description
        if (view.tooltipText != description) view.tooltipText = description
        view.isEnabled = enabled
        enablePreview(enabled && !busy && history != KeyboardContextualEdit.UNDO && history != KeyboardContextualEdit.REDO)
        view.alpha = if ((enabled || busy) && !muted) 1f else .38f
    }

    fun signalFailure() {
        view.signalKeyboardFailure()
    }
}

internal fun View.signalKeyboardFailure(): ObjectAnimator {
    val distance = 4 * resources.displayMetrics.density
    return ObjectAnimator.ofFloat(this, View.TRANSLATION_X,
        0f, -distance, distance, -distance / 2, 0f).setDuration(200L).apply { start() }
}
