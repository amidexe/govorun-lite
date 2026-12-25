// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.dictation

import android.view.inputmethod.InputConnection
import ru.govorun.keyboard.editor.clearSlate
import ru.govorun.keyboard.editor.editorSelection
import ru.govorun.keyboard.editor.keyboardEditMinimumForRoute
import ru.govorun.keyboard.editor.learningAllowed
import ru.govorun.keyboard.editor.refreshCase
import ru.govorun.keyboard.editor.resetTextImprovement
import ru.govorun.keyboard.*
import ru.govorun.keyboard.suggestions.ContinuationChoice
import ru.govorun.keyboard.suggestions.beforeHistoryEdit
import ru.govorun.keyboard.suggestions.savePersonalContinuation
import ru.govorun.keyboard.suggestions.schedulePersonalFlush
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.startManualEdit

internal fun KeyboardService.prepareDictationTarget(): DictationTarget? {
    val previous = if (textImprovement.isInitialized()) textImprovement.value.deliveredTarget() else null
    resetTextImprovement()
    return captureEditor()?.let { DictationTarget(it, editorSelection(it.connection), previous, quickPaste.pendingInput) }
}

internal fun KeyboardService.onTranscript(editor: Long, text: String, kind: DictationInsertionKind): Boolean {
    val target = dictationTarget?.takeIf { it.recordingEpoch == editor }
    val inserted = RecoveryText.didInsert(text) {
        if (target == null || !ownsEditor(target.field) || !target.acceptsCaret()) {
            RecoveryText.keep(text)
            refreshBar()
        } else {
            insertTranscript(target.field.connection, text, kind, target)
        }
    }
    // Keep a rejected fragment and the rest of this phrase together, in order.
    if (!inserted && dictationTarget === target) dictationTarget = null
    return inserted
}

private fun KeyboardService.insertTranscript(ic: InputConnection, text: String, kind: DictationInsertionKind,
                                            target: DictationTarget? = null, recovered: Boolean = false) {
    if (!visible || password || !backspace.release(ic)) {
        RecoveryText.keep(text)
        refreshBar()
        return
    }
    if (kind == DictationInsertionKind.FINAL || kind == DictationInsertionKind.UNTRACKED) startManualEdit()
    else if (textImprovement.isInitialized()) textImprovement.value.forget()
    editing.clearTypingOffer()
    beforeHistoryEdit(ic, letters = true)
    clearSlate()
    if (kind == DictationInsertionKind.FINAL) confirmKeptDictation(ic)
    val tracked = kind != DictationInsertionKind.UNTRACKED
    val previous = target?.previousInsertion
    val inserted = dictationEditor.insert(ic, text, kind,
        allowUndo = (tracked || recovered) && canDeleteDictation(),
        learning = if (tracked && learningAllowed()) ::dictationLearningContext else null,
        processing = voice.phase == VoicePhase.PROCESSING)
    if (inserted == null) RecoveryText.keep(text)
    else {
        if (text.isNotBlank()) {
            quickPaste.inputCommitted(if (target != null) target.pasteOffer else quickPaste.pendingInput)
        }
        target?.committed(inserted)
    }
    if (inserted != null && tracked) {
        if (!privateMode && isKeyboardToolTextField(currentInputEditorInfo)) {
            textImprovement.value.confirmInsertion(inserted, append = kind != DictationInsertionKind.FINAL,
                previous = previous, minimum = if (previous != null) keyboardEditMinimumForRoute() else 1)
        }
        inputMeter.dictation(text)
    }
    refreshBar()
}

private fun KeyboardService.dictationLearningContext(): DictationEditor.LearningContext {
    return DictationEditor.LearningContext(surface.keyboardLayout.tag,
        PersonalDictionary.profile(this).continuations.generation())
}

private fun KeyboardService.canDeleteDictation() =
    !privateMode && Appearance.prefs(this).keyboardPanelGesturesEnabled()

internal fun KeyboardService.canRestoreDictation() = dictationEditor.canRestore(currentInputConnection) && canDeleteDictation()

internal fun KeyboardService.canSwipeWhileFinishing() =
    dictationEditor.canDeleteWhileFinishing(currentInputConnection) && canDeleteDictation()

private fun KeyboardService.canSwipeToDelete() =
    visible && !password && canDeleteDictation() && (!voice.active || canSwipeWhileFinishing())

internal fun KeyboardService.previewDictationDeletion(select: Boolean): Boolean {
    if (!select) {
        dictationEditor.finishDeletion(currentInputConnection, commit = false)
        return true
    }
    val ic = currentInputConnection ?: return false
    return canSwipeToDelete() && backspace.release(ic) && dictationEditor.selectForDeletion(ic)
}

internal fun KeyboardService.deleteLastDictation() {
    if (!dictationEditor.finishDeletion(currentInputConnection, commit = canSwipeToDelete())) return
    resetTextImprovement()
    revision++
    clearSlate()
    refreshCase()
}

internal fun KeyboardService.restoreDictation() {
    if (RecoveryText.text.isNotEmpty()) {
        val ic = currentInputConnection ?: return
        val text = RecoveryText.text
        RecoveryText.clear()
        status = "Готово"
        RecoveryText.didInsert(text) {
            insertTranscript(ic, text, DictationInsertionKind.UNTRACKED, recovered = true)
        }
        return
    }
    val ic = currentInputConnection ?: return
    if (!visible || voice.active || !canRestoreDictation()) return
    if (!dictationEditor.restore(ic) { if (learningAllowed()) dictationLearningContext() else null }) return
    revision++
    clearSlate()
    refreshCase()
}

internal fun KeyboardService.discardDictationRestoreIfMoved(start: Int, end: Int) {
    if (dictationEditor.canRestore(currentInputConnection) && canDeleteDictation() &&
        dictationEditor.discardMovedRestore(currentInputConnection, start, end)) refreshBar()
}

internal fun KeyboardService.confirmKeptDictation(ic: InputConnection?) {
    val kept = dictationEditor.takeKeptText(ic, ::learningAllowed) ?: return
    learningWorker.execute {
        KeyboardTextContext.dictatedTransitions(kept.text) { history, word ->
            savePersonalContinuation(kept.context.language, ContinuationChoice(history, kept.context.generation), word, scheduleFlush = false)
        }
        schedulePersonalFlush(kept.context.generation)
    }
}
