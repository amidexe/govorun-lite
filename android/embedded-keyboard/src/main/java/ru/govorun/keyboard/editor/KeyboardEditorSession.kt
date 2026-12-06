// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.suggestions.beforeHistoryEdit
import ru.govorun.keyboard.suggestions.reviseWordAtCursor
import ru.govorun.keyboard.ui.cancelEditorGesture
import ru.govorun.keyboard.ui.clearInlineAutofill
import ru.govorun.keyboard.ui.closeToolPanel
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.resetTools

internal fun KeyboardService.startDeleteRepeat(): HeldDeleteAction? {
    val connection = currentInputConnection ?: return null
    val session = epoch
    val repeat = Any()
    val byWord = Appearance.prefs(this).backspaceAccelerationEnabled() &&
        backspace.supportsWords(currentInputEditorInfo, password)
    var edited = false
    fun current() = visible && epoch == session && currentInputConnection === connection &&
        (!voice.active || voice.canEditRecordingField)
    fun edit(action: () -> Boolean): Boolean {
        if (!current() || (gestures.activeDeleteRepeat != null && gestures.activeDeleteRepeat !== repeat)) return false
        if (gestures.activeDeleteRepeat == null) {
            gestures.activeDeleteRepeat = repeat
            root.keepScreenOn = true
            header.resetTools()
            gestures.spaceDragSelection = null
            typedSuggestions.cancel()
            main.removeCallbacks(refreshTyped)
            editing.clearTypingOffer()
            clearEditorAction()
            if (canRememberDeletion())
                deletionCandidate = KeyboardDeletionSnapshot.capture(connection)?.let { connection to it }
        }
        if (voice.active) deletionCandidate = null
        beforeHistoryEdit(connection, deletion = true)
        if (!ru.govorun.input.EditorCommands.batch(connection, action)) return false
        dictationEditor.forgetInsertion()
        if (voice.canEditRecordingField) dictationTarget?.recordEditorEdit(connection)
        revision++; spaceTap = null; pendingTypedSuggestions = false
        if (!voice.active) status = "Готово"
        clearSlate(redraw = !edited)
        edited = true
        return true
    }
    return HeldDeleteAction(
        perform = { edit { backspace.deleteRepeatStep(connection, byWord, currentInputEditorInfo) } },
        clearAll = { historyLearning.discardPending(); edit { backspace.clearAll(connection) } },
        byWord = byWord,
        finish = {
            if (gestures.activeDeleteRepeat === repeat) {
                gestures.activeDeleteRepeat = null
                root.keepScreenOn = false
                if (current()) {
                    refreshCase()
                    finishDeletionUndo()
                    if (edited) reviseWordAtCursor() else refreshBar()
                }
                deletionCandidate = null
            }
        },
    )
}

internal fun KeyboardService.invalidateEditor(preserveTypedWord: Boolean = false) {
    inlineSpellingLanguage = null
    dictationTarget = null
    gestures.endField(epoch, currentInputConnection)
    if (surfaceInitialized) surface.cancelEditorGesture()
    if (headerInitialized) header.deleteGesture.cancel(header.deleteButton)
    if (rootInitialized) root.keepScreenOn = false
    resetTextImprovement()
    editing.reset()
    closeToolPanel()
    clearEditorAction()
    if (headerInitialized) header.resetTools()
    clearInlineAutofill()
    if (!preserveTypedWord) backspace.release(currentInputConnection)
    if (surfaceInitialized) surface.hasTypedSymbol = false
    epoch++; revision++; queuedSwipes.clear(); spaceTap = null; dictationEditor.reset(); typedDigit = null; resetCorrectionHistory(); clearSlate()
}

internal fun KeyboardService.clearSlate(
    keepReplacement: Boolean = false,
    keepCandidates: Boolean = false,
    redraw: Boolean = true,
) {
    typedSuggestions.cancel()
    main.removeCallbacks(refreshTyped)
    reviseWord = false
    wordEdit.clear(keepReplacement)
    suggestions.clear(keepCandidates)
    if (redraw) refreshBar()
}

internal fun KeyboardService.canReadLearnedWords() = KeyboardTextContext.allowsPersonalVocabulary(currentInputEditorInfo) &&
    Appearance.prefs(this).getBoolean("learn_words", true)

internal fun KeyboardService.learningAllowed() = !privateMode && KeyboardTextContext.allowsPersonalLearning(currentInputEditorInfo) &&
    Appearance.prefs(this).getBoolean("learn_words", true)

internal fun KeyboardService.validReplacement(pending: ManualReplacement, ic: InputConnection): Boolean =
    learningAllowed() && pending.matches(epoch, ic)
