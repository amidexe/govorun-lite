// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.text.InputType
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.KeyboardEditingStyles
import ru.govorun.keyboard.ui.showNotice
import ru.govorun.keyboard.ui.signalEditFailure

internal fun KeyboardService.canImproveText(): Boolean =
    canUseTextTools() && isKeyboardToolTextField(currentInputEditorInfo)

internal fun KeyboardService.recordingEditAvailable() =
    !privateMode && isKeyboardToolTextField(currentInputEditorInfo) && voice.dictationStylingEnabled != null

internal fun KeyboardService.canUseClipboard(): Boolean = canUseTextTools() && !surface.compact

internal fun KeyboardService.canSelectAll(): Boolean =
    visible && surfaceInitialized && !surface.compact && !voice.active && currentInputConnection != null &&
        currentInputEditorInfo?.let { !it.expectsRawKeys() } == true

internal fun KeyboardService.selectAll() {
    val connection = currentInputConnection ?: return
    if (canSelectAll() && backspace.release(connection)) {
        connection.performContextMenuAction(android.R.id.selectAll)
    }
}

internal fun KeyboardService.canCopySelection(): Boolean =
    canUseClipboard() && currentInputConnection != null && editing.selection != null

internal fun KeyboardService.copySelection() {
    val connection = currentInputConnection ?: return
    if (canCopySelection() && backspace.release(connection)) {
        connection.performContextMenuAction(android.R.id.copy)
    }
}

internal fun KeyboardService.canUseTextTools(): Boolean =
    visible && surfaceInitialized && !surface.numeric && !surface.emoji &&
        !privateMode && !voice.active && currentInputEditorInfo?.inputType?.and(InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT

internal fun KeyboardService.toolEditState() = if (!canImproveText()) KeyboardEditState.UNAVAILABLE
    else if (textImprovement.isInitialized()) textImprovement.value.state else KeyboardEditState.READY

internal fun KeyboardService.defaultEditAvailable() = canImproveText() && textEditHost.keyboardSmartEditsAvailable

internal fun KeyboardService.keyboardEditMinimumForRoute() = if (selfHostedEdits()) 1 else textEditHost.keyboardEditMinimumCharacters

internal fun KeyboardService.shortEditMinimum() = keyboardEditMinimumForRoute().takeIf { it > 1 && textImprovement.value.belowMinimum(it) }

internal fun KeyboardService.selfHostedEdits() = textEditHost.keyboardUsesOwnServer

internal fun KeyboardService.editShortcuts() = if (defaultEditAvailable())
    KeyboardEditingStyles.shortcuts(Appearance.prefs(this), textEditHost.keyboardEditStyles())
else emptyList()

internal fun KeyboardService.improveText(
    style: String? = null, undo: Boolean = false, expected: Pair<Int, Int>? = null,
) {
    if (!canImproveText()) {
        improvementFeedback(R.string.keyboard_proofread_plain)
        return
    }
    val connection = currentInputConnection ?: return improvementFeedback(R.string.keyboard_proofread_plain)
    if (!backspace.release(connection)) {
        improvementFeedback(R.string.keyboard_proofread_plain)
        return
    }
    if (undo) {
        textImprovement.value.toggleEdit()
        return
    }
    textEditHost.keyboardEditNetworkBlock?.let {
        header.showNotice(it)
        return
    }
    textImprovement.value.click(style, expected, keyboardEditMinimumForRoute()) {
        if (!textEditHost.keyboardSmartEditsAvailable ||
            style != null && textEditHost.keyboardEditStyles().none { it.id == style }) {
            improvementFeedback(if (selfHostedEdits()) R.string.keyboard_proofread_own_unavailable
                else R.string.keyboard_proofread_unavailable)
            false
        } else true
    }
}

internal fun KeyboardService.improvementFeedback(message: Int) {
    if (message == R.string.keyboard_proofread_applied || message == R.string.keyboard_proofread_undone ||
        message == R.string.keyboard_proofread_unchanged) {
        header.announceForAccessibility(getString(message))
        return
    }
    header.showNotice(getString(message))
    header.signalEditFailure()
}

internal fun KeyboardService.pasteClipboard(text: String): Boolean {
    val connection = currentInputConnection ?: return false
    if (!canUseClipboard() || !backspace.release(connection)) return false
    val before = editorSelection(connection)
    if (!connection.commitText(text, 1)) return false
    // A remote InputConnection can acknowledge dispatch even when the editor rejects the paste.
    if (before != null && editorSelection(connection) == before) return false
    resetTextImprovement()
    afterToolEdit()
    return true
}

internal fun KeyboardService.afterToolEdit() {
    editing.reset()
    clearEditorAction()
    historyLearning.discardPending()
    dictationEditor.forgetInsertion()
    resetCorrectionHistory()
    revision++; spaceTap = null; gestures.expectedSelection.reset(); pendingTypedSuggestions = false
    clearSlate(); refreshCase()
}

internal fun KeyboardService.resetTextImprovement() {
    if (textImprovement.isInitialized()) textImprovement.value.reset()
}

internal fun KeyboardService.playKeySound(value: String) {
    if (headerInitialized && header.playedCompactKeyOnContact(value)) return
    if (surfaceInitialized) surface.pressSounds.activate(value) else playKeyboardKeySound(value)
}
