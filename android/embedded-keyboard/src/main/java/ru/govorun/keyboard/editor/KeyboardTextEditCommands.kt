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
import ru.govorun.keyboard.ui.updateParagraphAction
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

internal fun KeyboardService.cutSelection() {
    val connection = currentInputConnection ?: return
    if (!canCopySelection() || !backspace.release(connection)) return
    // A stale selection must not turn into a cut of the whole field. Let the editor
    // own both the clipboard and deletion, including any refusal or undo history.
    if (!connection.getSelectedText(0).isNullOrEmpty() && connection === currentInputConnection && canCopySelection()) {
        connection.performContextMenuAction(android.R.id.cut)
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

internal fun KeyboardService.editShortcuts() = if (canImproveText())
    KeyboardEditingStyles.shortcuts(Appearance.prefs(this), textEditHost.keyboardEditStyles())
else emptyList()

internal fun KeyboardService.previewStyle(range: Pair<Int, Int>, wholeField: Boolean): KeyboardStylePreview? {
    val ic = currentInputConnection ?: return null
    if (!defaultEditAvailable() || !backspace.release(ic)) return null
    return textImprovement.value.previewStyle(range, keyboardEditMinimumForRoute(), wholeField)
}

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
    textEditHost.keyboardEditNetworkNotice(this)?.let { notice ->
        header.showNotice(notice.label.toString(), notice.action)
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
    if (message == R.string.keyboard_proofread_unchanged) {
        header.showNotice(getString(message))
        return
    }
    if (message == R.string.keyboard_proofread_applied || message == R.string.keyboard_proofread_undone) {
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
    val inserted = if (textEditHost.keyboardLinkCleaningEnabled) clipboardLinkCleaner.clean(text) else text
    if (!connection.commitText(inserted, 1)) return false
    // A remote InputConnection can acknowledge dispatch even when the editor rejects the paste.
    val after = if (before != null) editorSelection(connection) else null
    if (before != null && after == before) return false
    resetTextImprovement()
    afterToolEdit()
    // The IME moved the caret. Its acknowledgement is not a tap on the next word.
    if (after != null && after.first == after.second) gestures.expectedSelection.expect(after.first, after.second)
    // Resolve the new paragraph before the clipboard releases the row.
    updateParagraphAction()
    return true
}

internal fun KeyboardService.afterToolEdit(keepDeletionUndo: Boolean = false) {
    editing.reset()
    clearEditorAction(keepDeletionUndo = keepDeletionUndo)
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
    if (headerInitialized && header.playedCompactKeySound(value)) return
    if (surfaceInitialized) surface.pressSounds.activate(value) else playKeyboardKeySound(value)
}
