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
import ru.govorun.keyboard.ui.resetTools
import ru.govorun.keyboard.ui.updateTemplates

internal fun KeyboardService.clearEditorAction() {
    actionTask?.let(main::removeCallbacks)
    actionTask = null
    editorAction = null
    aliasEnd = null
    aliasWaitingForTemplates = null
    deletionCandidate = null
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
                    Toast.makeText(this, R.string.keyboard_clipboard_paste_failed, Toast.LENGTH_SHORT).show()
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

internal fun KeyboardService.offerDeletionUndo() {
    val (connection, original) = deletionCandidate ?: return
    if (!canRememberDeletion() || currentInputConnection !== connection ||
        !KeyboardDeletionSnapshot.empty(connection)) return
    deletionCandidate = null
    val session = epoch
    editorAction = KeyboardLocalAction(getString(R.string.keyboard_restore_deleted), restore = true) {
        clearEditorAction()
        if (epoch == session && canRememberDeletion() && currentInputConnection === connection &&
            KeyboardDeletionSnapshot.empty(connection) && connection.commitText(original, 1)) {
            afterToolEdit()
        } else refreshBar()
    }
    val expiry = Runnable { clearEditorAction(); refreshBar() }
    actionTask = expiry
    main.postDelayed(expiry, 15_000L)
    refreshBar()
}

internal fun KeyboardService.finishDeletionUndo() {
    offerDeletionUndo()
    // A partial deletion can leave text in the field. Never offer its snapshot for a later edit.
    deletionCandidate = null
}

internal fun KeyboardService.selectionForEditorAction(start: Int, end: Int) {
    if (start == 0 && end == 0 && deletionCandidate != null) offerDeletionUndo()
    val leftAlias = aliasEnd?.let { caret ->
        (start != caret || end != caret) && currentInputConnection?.let(EditorOps::position) != (caret to caret)
    } == true
    val typedAfterUndo = editorAction?.restore == true && (start > 0 || end > 0) &&
        currentInputConnection?.let(KeyboardDeletionSnapshot::empty) == false
    if (leftAlias || typedAfterUndo) {
        clearEditorAction()
        refreshBar()
    }
}
