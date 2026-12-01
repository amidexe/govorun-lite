// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.dictation

import android.view.inputmethod.InputConnection
import ru.govorun.keyboard.editor.clearSlate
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

internal fun KeyboardService.onTranscript(editor: Long, text: String, kind: DictationInsertionKind) {
    val target = dictationTarget
    if (target == null || target.field.epoch != editor || !ownsEditor(target.field) || !target.acceptsCaret()) {
        if (target?.field?.epoch == editor) dictationTarget = null
        RecoveryText.keep(text)
        refreshBar()
        return
    }
    insertTranscript(target.field.connection, text, kind, target)
}

private fun KeyboardService.insertTranscript(ic: InputConnection, text: String, kind: DictationInsertionKind,
                                            target: DictationTarget? = null) {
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
    val inserted = dictationEditor.insert(ic, text, kind,
        allowUndo = tracked && canDeleteDictation(),
        learning = if (tracked && learningAllowed()) ::dictationLearningContext else null,
        processing = voice.phase == VoicePhase.PROCESSING)
    if (inserted == null) RecoveryText.keep(text)
    else target?.committed(inserted)
    if (inserted != null && tracked) {
        if (!privateMode && isKeyboardToolTextField(currentInputEditorInfo)) {
            textImprovement.value.confirmInsertion(inserted, append = kind != DictationInsertionKind.FINAL)
        }
        inputMeter.dictation(text)
    }
    refreshBar()
}

private fun KeyboardService.dictationLearningContext(): DictationEditor.LearningContext {
    return DictationEditor.LearningContext(if (surface.russian) "ru" else "en",
        PersonalDictionary.profile(this).continuations.generation())
}

private fun KeyboardService.canDeleteDictation() =
    !privateMode && Appearance.prefs(this).keyboardPanelGesturesEnabled()

internal fun KeyboardService.canRestoreDictation() = dictationEditor.canRestore(currentInputConnection) && canDeleteDictation()

internal fun KeyboardService.canSwipeWhileFinishing() =
    dictationEditor.canDeleteWhileFinishing(currentInputConnection) && canDeleteDictation()

internal fun KeyboardService.deleteLastDictation() {
    val ic = currentInputConnection ?: return
    if (!visible || !canDeleteDictation() || (voice.active && !canSwipeWhileFinishing())) return
    if (!dictationEditor.delete(ic) { backspace.release(ic) }) return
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
        insertTranscript(ic, text, DictationInsertionKind.UNTRACKED)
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
