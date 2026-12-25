// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.EditorOps
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.R
import ru.govorun.keyboard.isKeyboardToolTextField
import ru.govorun.keyboard.ui.KeyboardTemplates
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.showKeyboardNotice
import ru.govorun.keyboard.ui.resetTools
import ru.govorun.keyboard.ui.updateTemplates

internal fun KeyboardService.clearEditorAction(keepDeletionUndo: Boolean = false) {
    actionTask?.let(main::removeCallbacks)
    actionTask = null
    editorAction = null
    aliasEnd = null
    aliasWaitingForTemplates = null
    deletionCandidate = null
    if (!keepDeletionUndo) deletionUndo.clear()
}

internal fun KeyboardService.warmTemplates() {
    if (!privateMode && !templates.loaded && !loadingTemplates) {
        loadingTemplates = true
        updateTemplates(applied = {
            val connection = aliasWaitingForTemplates
            aliasWaitingForTemplates = null
            if (connection != null && connection === currentInputConnection) scheduleAlias(connection)
        }) { templates.read(); KeyboardTemplates.Save.SAVED }
    }
}

internal fun KeyboardService.scheduleAlias(ic: InputConnection) {
    if (!canUseClipboard()) return
    if (!templates.loaded) {
        aliasWaitingForTemplates = ic
        warmTemplates()
        return
    }
    if (!templates.hasAliases) return
    actionTask?.let(main::removeCallbacks)
    val session = epoch
    val task = Runnable {
        actionTask = null
        if (epoch != session || ic !== currentInputConnection || !canUseClipboard()) return@Runnable
        val range = readKeyboardAlias(ic) ?: return@Runnable
        val template = templates.findAlias(range.value) ?: return@Runnable
        header.resetTools()
        aliasEnd = range.end
        val preview = template.text.lineSequence().first(String::isNotBlank).trim().take(80)
        editorAction = KeyboardLocalAction(
            getString(R.string.keyboard_template_suggestion, template.alias), preview = preview,
        ) {
            if (epoch == session && currentInputConnection === ic &&
                canUseClipboard() && backspace.release(ic) && readKeyboardAlias(ic) == range &&
                templates.findAlias(range.value) == template) {
                val end = range.start + template.text.length
                if (ru.govorun.input.EditorCommands.replaceRange(ic, range.start, range.end, template.text,
                        range.end, range.end, end, end)) {
                    resetTextImprovement()
                    afterToolEdit()
                } else {
                    clearEditorAction()
                    refreshBar()
                    showKeyboardNotice(R.string.keyboard_clipboard_paste_failed)
                }
            } else {
                clearEditorAction()
                refreshBar()
            }
        }
        refreshBar()
    }
    actionTask = task
    main.postDelayed(task, 70L)
}

internal fun KeyboardService.canRememberDeletion() =
    visible && !voice.active && !privateMode && isKeyboardToolTextField(currentInputEditorInfo)

internal fun KeyboardService.beginDeletionUndo(connection: InputConnection) {
    val keep = canRememberDeletion() && deletionUndo.lastOrNull()?.matches(connection) == true
    clearEditorAction(keepDeletionUndo = keep)
}

internal fun KeyboardService.resumeDeletionUndo(connection: InputConnection, retry: Boolean = false) {
    val previous = deletionUndo.lastOrNull() ?: return
    if (!canRememberDeletion() || currentInputConnection !== connection) {
        deletionUndo.clear()
    } else if (previous.matches(connection)) {
        showDeletionUndo(connection, previous)
    } else if (retry) {
        val session = epoch
        val pending = Runnable {
            actionTask = null
            if (epoch == session && deletionUndo.lastOrNull() === previous) resumeDeletionUndo(connection)
        }
        actionTask = pending
        main.postDelayed(pending, 120L)
    } else deletionUndo.clear()
    if (headerInitialized && header.holdingRestore && deletionUndo.isEmpty()) refreshBar()
}

internal fun KeyboardService.offerDeletionUndo() {
    val (connection, original) = deletionCandidate ?: return
    if (!canRememberDeletion() || currentInputConnection !== connection ||
        !KeyboardDeletionSnapshot.empty(connection)) return
    deletionCandidate = null
    rememberDeletion(connection, KeyboardDeletionSnapshot.Swipe(0, original, ""))
}

internal fun KeyboardService.offerSwipeDeletionUndo(connection: InputConnection, deletion: KeyboardDeletionSnapshot.Swipe) {
    val session = epoch
    fun showIfConfirmed(): Boolean {
        if (epoch != session || currentInputConnection !== connection ||
            !canRememberDeletion() || !deletion.matches(connection)) return false
        rememberDeletion(connection, deletion)
        return true
    }
    if (showIfConfirmed()) return
    // An InputConnection can acknowledge the deletion before its text snapshot is updated.
    val retry = Runnable {
        actionTask = null
        if (!showIfConfirmed() && epoch == session && currentInputConnection === connection) {
            resumeDeletionUndo(connection)
        }
    }
    actionTask = retry
    main.postDelayed(retry, 120L)
}

private fun KeyboardService.rememberDeletion(connection: InputConnection, deletion: KeyboardDeletionSnapshot.Swipe) {
    val previous = deletionUndo.lastOrNull()
    if (previous != null && !deletion.restores(previous.remaining)) deletionUndo.clear()
    if (deletionUndo.size == 8) deletionUndo.removeFirst()
    deletionUndo.addLast(deletion)
    showDeletionUndo(connection, deletion)
}

// An editor can restart input after clearing its contents. A package name or an integer
// field ID alone is not enough to transfer deleted text to a new connection.
internal fun KeyboardService.deletionAfterRestart(): (() -> Unit)? {
    val action = editorAction ?: return null
    val previous = action.restoreField ?: return null
    val field = captureEditor() ?: return null
    val deletion = deletionUndo.lastOrNull() ?: return null
    if (!previous.sameViewAs(field) || !canRememberDeletion() || deletion.remaining.isNotEmpty() ||
        action.expiresAt <= SystemClock.uptimeMillis()) return null
    return {
        if (field.connection === currentInputConnection && deletion.matches(field.connection) &&
            action.expiresAt > SystemClock.uptimeMillis()) {
            deletionUndo.addLast(deletion)
            showDeletionUndo(field.connection, deletion, action.expiresAt)
        }
    }
}

private fun KeyboardService.showDeletionUndo(
    connection: InputConnection,
    deletion: KeyboardDeletionSnapshot.Swipe,
    expiresAt: Long = SystemClock.uptimeMillis() + 15_000L,
) {
    val session = epoch
    val isCurrent = {
        epoch == session && canRememberDeletion() && currentInputConnection === connection &&
            SystemClock.uptimeMillis() < expiresAt &&
            deletionUndo.lastOrNull() === deletion && deletion.matches(connection)
    }
    actionTask?.let(main::removeCallbacks)
    if (deletion.remaining.isEmpty()) editing.reset()
    editorAction = KeyboardLocalAction(
        getString(R.string.keyboard_restore_deleted), restoreCaret = deletion.caret, isCurrent = isCurrent,
        restoreField = if (deletion.remaining.isEmpty()) captureEditor() else null, expiresAt = expiresAt,
    ) {
        val restore = isCurrent()
        clearEditorAction(keepDeletionUndo = restore)
        if (restore) {
            val previous = deletionUndo.getOrNull(deletionUndo.lastIndex - 1)
            val restored = ru.govorun.input.EditorCommands.batch(connection) {
                if (!connection.commitText(deletion.removed, 1)) false
                else {
                    if (previous != null && previous.caret != deletion.caret + deletion.removed.length) {
                        connection.setSelection(previous.caret, previous.caret)
                    }
                    true
                }
            }
            if (restored && epoch == session && currentInputConnection === connection && deletionUndo.lastOrNull() === deletion) {
                deletionUndo.removeLast()
                afterToolEdit(keepDeletionUndo = true)
            }
            if (epoch == session && currentInputConnection === connection) resumeDeletionUndo(connection, retry = restored)
        }
        refreshBar()
    }
    val expiry = Runnable { clearEditorAction(); refreshBar() }
    actionTask = expiry
    main.postAtTime(expiry, expiresAt)
    refreshBar()
}

internal fun KeyboardService.finishDeletionUndo() {
    val (connection, original) = deletionCandidate ?: return
    deletionCandidate = null
    if (!canRememberDeletion() || connection !== currentInputConnection) return
    // Acknowledgement can arrive after endBatchEdit. Only retry the same unconfirmed
    // deletion, never a partial deletion that left different text in the field.
    if (KeyboardDeletionSnapshot.empty(connection)) {
        rememberDeletion(connection, KeyboardDeletionSnapshot.Swipe(0, original, ""))
        return
    }
    val live = KeyboardDeletionSnapshot.capture(connection)
    if (live != null && live != original) return
    offerSwipeDeletionUndo(connection, KeyboardDeletionSnapshot.Swipe(0, original, ""))
}

internal fun KeyboardService.finishFollowingDeletion(connection: InputConnection) {
    val previous = deletionUndo.lastOrNull() ?: return
    if (!canRememberDeletion() || connection !== currentInputConnection) {
        clearEditorAction()
        return
    }
    val deletion = KeyboardDeletionSnapshot.captureFollowing(connection, previous)
    if (deletion != null) rememberDeletion(connection, deletion)
    else resumeDeletionUndo(connection)
}

internal fun KeyboardService.selectionForEditorAction(start: Int, end: Int) {
    if (start == 0 && end == 0 && deletionCandidate != null) offerDeletionUndo()
    val leftAlias = aliasEnd?.let { caret ->
        (start != caret || end != caret) && currentInputConnection?.let(EditorOps::position) != (caret to caret)
    } == true
    val leftRestore = editorAction?.let { action ->
        action.restoreCaret?.let { caret -> (start != caret || end != caret) && !action.isCurrent() }
    } == true
    if (leftAlias || leftRestore) {
        clearEditorAction()
        refreshBar()
    }
}
