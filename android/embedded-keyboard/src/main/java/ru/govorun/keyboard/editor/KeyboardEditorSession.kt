// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.suggestions.beforeHistoryEdit
import ru.govorun.keyboard.suggestions.reviseWordAtCursor
import ru.govorun.keyboard.ui.cancelDictationSwipe
import ru.govorun.keyboard.ui.cancelEditorGesture
import ru.govorun.keyboard.ui.clearInlineAutofill
import ru.govorun.keyboard.ui.closeToolPanel
import ru.govorun.keyboard.ui.isKeyboardPasswordInput
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.recheckTypingOffer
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
    fun begin(): Boolean {
        if (!current() || (gestures.activeDeleteRepeat != null && gestures.activeDeleteRepeat !== repeat)) return false
        if (gestures.activeDeleteRepeat == null) {
            gestures.activeDeleteRepeat = repeat
            root.keepScreenOn = true
            header.resetTools()
            typedSuggestions.cancel()
            main.removeCallbacks(refreshTyped)
            editing.forgetInput()
            beginDeletionUndo(connection)
            if (canRememberDeletion())
                deletionCandidate = KeyboardDeletionSnapshot.capture(connection)?.let { connection to it }
        }
        return true
    }
    fun edit(action: () -> Boolean): Boolean {
        if (!begin()) return false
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
        previewClear = { over ->
            if (over) begin() && backspace.release(connection) && gestures.previewClear(session, connection)
            else gestures.finishClear(epoch, currentInputConnection, commit = false)
        },
        commitClear = {
            edit { gestures.finishClear(session, connection, commit = true) }
                .also { if (it) historyLearning.discardPending() }
        },
        finish = {
            if (gestures.activeDeleteRepeat === repeat) {
                gestures.finishClear(epoch, currentInputConnection, commit = false)
                gestures.activeDeleteRepeat = null
                root.keepScreenOn = false
                if (current()) {
                    refreshCase()
                    finishDeletionUndo()
                    if (editorAction == null) finishFollowingDeletion(connection)
                    if (edited) recheckTypingOffer()
                    if (edited) reviseWordAtCursor() else refreshBar()
                }
                deletionCandidate = null
            }
        },
    )
}

internal fun KeyboardService.invalidateEditor(preserveTypedWord: Boolean = false, sameEditor: Boolean = false) {
    main.removeCallbacks(refreshParagraphAction)
    dictationTarget = null
    if (headerInitialized) header.cancelDictationSwipe()
    gestures.endField(epoch, currentInputConnection)
    if (surfaceInitialized) {
        surface.swipePreview?.stop()
        surface.cancelEditorGesture()
    }
    if (headerInitialized) header.deleteGesture.cancel(header.deleteButton)
    if (rootInitialized) root.keepScreenOn = false
    resetTextImprovement()
    editing.reset()
    val restoreDeletion = if (sameEditor) deletionAfterRestart() else null
    closeToolPanel()
    clearEditorAction()
    if (headerInitialized) {
        header.commandBar.cancelPendingInputEvents()
        header.compactEditButton.cancelPendingInputEvents()
        header.resetTools(preserveAutomatic = sameEditor)
    }
    clearInlineAutofill()
    if (!preserveTypedWord) backspace.release(currentInputConnection)
    if (surfaceInitialized) surface.hasTypedSymbol = false
    epoch++; revision++; queuedSwipes.clear(); spaceTap = null; dictationEditor.reset(); typedDigit = null; resetCorrectionHistory()
    // sameEditor includes the input type and IME options, including the no-learning flag.
    // Only keep the drawing when the same field restarts at the tracked caret.
    val info = currentInputEditorInfo
    val restoring = sameEditor && info != null && info.initialSelStart >= 0 &&
        info.initialSelStart == info.initialSelEnd && info.initialSelStart == wordEdit.end &&
        !isKeyboardPasswordInput(info.inputType)
    clearSlate(waitForCaret = restoring)
    restoreDeletion?.invoke()
}

internal fun KeyboardService.clearSlate(
    keepReplacement: Boolean = false,
    keepCandidates: Boolean = false,
    redraw: Boolean = true,
    waitForCaret: Boolean = false,
) {
    typedSuggestions.cancel()
    main.removeCallbacks(refreshTyped)
    reviseWord = false
    wordEdit.clear(keepReplacement)
    val hold = waitForCaret && visible && !password && headerInitialized && !header.recovering &&
        header.candidateStrip.isShown
    suggestions.clear(keepCandidates, waitForCaret = hold)
    if (hold && suggestions.holdingVisibleOffer) {
        // Results (including an empty result) replace the row immediately. Bound
        // the display-only hold if a remote editor never confirms the new caret.
        main.removeCallbacks(expireCaretRow)
        main.postDelayed(expireCaretRow, 500L)
    }
    // The old words can stay on screen, but they no longer describe the editor.
    if (headerInitialized) header.suggestions.invalidateOffer()
    if (redraw) refreshBar()
}

internal fun KeyboardService.canReadLearnedWords() = KeyboardTextContext.allowsPersonalVocabulary(currentInputEditorInfo) &&
    Appearance.prefs(this).getBoolean("learn_words", true)

internal fun KeyboardService.learningAllowed() = !privateMode && KeyboardTextContext.allowsPersonalLearning(currentInputEditorInfo) &&
    Appearance.prefs(this).getBoolean("learn_words", true)

internal fun KeyboardService.validReplacement(pending: ManualReplacement, ic: InputConnection): Boolean =
    learningAllowed() && pending.matches(epoch, ic)
