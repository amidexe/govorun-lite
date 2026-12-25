// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import ru.govorun.keyboard.EditorOps
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.dictation.discardDictationRestoreIfMoved
import ru.govorun.keyboard.suggestions.reviseWordAtCursor
import ru.govorun.keyboard.ui.*

internal fun KeyboardService.handleSelectionUpdate(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int) {
    // A temporary selection must not invalidate dictation, undo or the toolbar.
    if (dictationEditor.consumePreviewUpdate(currentInputConnection, a, b, c, d)) return
    if (textImprovement.isInitialized() && textImprovement.value.isPreviewSelection(c, d)) return
    val fromToolbar = (a != c || b != d) && headerInitialized &&
        header.commandBar.caretMoves.acknowledge(android.os.SystemClock.uptimeMillis(), a, b, c, d) { distance ->
            // No extra editor reads for ordinary steps or for private fields.
            if (privateMode || distance > 64) false else {
                val ic = currentInputConnection
                val crossed = if (c < a) ic?.getTextAfterCursor(distance, 0) else ic?.getTextBeforeCursor(distance, 0)
                crossed?.length == distance && EditorOps.previousGrapheme(crossed.toString()) == 0
            }
        }
    val collapsedSelection = editing.selection != null && c == d && c >= 0
    if (a != c || b != d) {
        dictationTarget?.let { target ->
            if (!password && voice.canEditRecordingField && ownsEditor(target.field)) target.noticeCaret(c, d)
        }
        if (!privateMode) quickPaste.editorSelectionChanged(epoch, currentInputConnection, a, b, c, d)
        val selectionChanged = observeSelectionForTextEdit(c, d)
        if (selectionChanged && editing.selection != null && headerInitialized) header.commandBar.moveTo(selection = true)
        if (gestures.activeDeleteRepeat == null && (selectionChanged || (headerInitialized && header.showsCompactTextEdit))) refreshBar()
    }
    discardDictationRestoreIfMoved(c, d)
    if ((a != c || b != d) && textImprovement.isInitialized()) textImprovement.value.selectionChanged(c, d)
    val wasRapid = backspace.needsRapidConfirmation
    val expectedComposition = backspace.onSelectionChanged(currentInputConnection, a, b, c, d, e, f)
    if (wasRapid && !backspace.needsRapidConfirmation && !expectedComposition && learningAllowed()) historyLearning.discardPending()
    val expectedEditUpdate = gestures.expectedSelection.isBelatedExpectedUpdate(a,c,b,d)
    if (!expectedEditUpdate) gestures.expectedSelection.reset()
    if (gestures.activeDeleteRepeat == null) selectionForEditorAction(c, d)
    spaceTap?.let { if (!expectedEditUpdate) spaceTap = null }
    wordEdit.replacement?.let { pending -> if(currentInputConnection?.let { validReplacement(pending,it) }!=true)wordEdit.replacement=null }
    val selection = c to d
    // The editor acknowledges our own swipe commit with a selection update.
    val confirmsSwipe = wordEdit.undo?.let {
        it.editor == epoch && it.connection === currentInputConnection && it.end == c
    } == true
    val revise = c == d && c >= 0 && (a != c || b != d) &&
        editing.typedCaret != c && !expectedComposition && !expectedEditUpdate && !confirmsSwipe &&
        suggestions.accepted?.let { it.connection === currentInputConnection && it.end == c } != true
    val dragging = gestures.movingCursor || gestures.activeDeleteRepeat != null
    val tracked = wordEdit.end
    if (tracked != null && (c != tracked || d != tracked) &&
        currentInputConnection?.let { EditorOps.position(it) } != (tracked to tracked)) {
        // A collapsed move gets another word lookup below. A selection needs its tools now.
        clearSlate(waitForCaret = revise && !dragging && backspace.supportsWords(currentInputEditorInfo, password))
    }
    if (dragging) return
    val typingCaretMoved = editing.typedCaret != null && c == d && c >= 0 && editing.typedCaret != c &&
        !expectedComposition && !expectedEditUpdate && !confirmsSwipe
    val isCurrent = (revise || typingCaretMoved) &&
        currentInputConnection?.let { ic ->
            EditorOps.position(ic) ?: if (typingCaretMoved) readTypingCaret(ic)?.let { it to it } else null
        } == selection
    if (!expectedComposition || e < 0 || f != d) refreshCase()
    // A settled selection collapse is not typing. Resolve its paragraph without the idle delay.
    if (isCurrent && collapsedSelection) updateParagraphAction()
    else if (isCurrent && (typingCaretMoved || editing.paragraphCaret?.let { it != c } == true)) recheckTypingOffer()
    if (revise) {
        if (isCurrent) {
            currentInputConnection?.let { historyLearning.cancelTypedEdits(it, c) }
            reviseWordAtCursor(fromToolbar)
        } else {
            // Some editors report the new selection before their text snapshot catches up.
            restoreVisibleTypedSuggestions(expectedCaret = c, fromToolbar = fromToolbar)
        }
    }
    if (a != c || b != d) scheduleTypedRefresh()
}
