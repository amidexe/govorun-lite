// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.text.InputType
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.BackspaceEditing
import ru.govorun.keyboard.EditorOps
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardService.SpaceTap
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.isKeyboardLookup
import ru.govorun.keyboard.suggestions.reviseWordAtCursor
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.recheckTypingOffer

internal fun KeyboardService.commitSpace(ic: InputConnection, previous: SpaceTap?, beforeEdit: SurroundingText?,
    typedBeforeSpace: BackspaceEditing.TypedEvidence?): Boolean {
    if (password) return ic.commitText(" ", 1)
    val type = currentInputEditorInfo?.inputType ?: 0
    val variation = type and InputType.TYPE_MASK_VARIATION
    val enabled = (type and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
        variation !in listOf(InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_FILTER) &&
        KeyboardPreferences.doubleSpacePeriod(Appearance.prefs(this))
    // Read the pre-edit state once. A host may expose the old snapshot until endBatchEdit.
    val snapshot = beforeEdit ?: ru.govorun.input.EditorCommands.surrounding(ic, 3, 0)
    val before = snapshot?.let { it.text.take(minOf(it.selectionStart, it.selectionEnd)).toString() }
        ?: ic.getTextBeforeCursor(3, 0)?.toString().orEmpty()
    val end = snapshot?.takeIf { it.selectionStart == it.selectionEnd }?.let { it.offset + it.selectionEnd }
    // An explicit space immediately after a moved separator accepts that same separator.
    if (previous?.punctuation != null && previous.end == end && before.endsWith(' ') &&
        before.getOrNull(before.length - 2) == previous.punctuation) return true
    fun commitSingleSpace(): Boolean {
        if (!ic.commitText(" ", 1)) return false
        if (end != null) gestures.expectedSelection.expect(end + 1, end + 1)
        backspace.rememberCommittedSpace(ic, beforeEdit, surface.typingTapTime, typedBeforeSpace)
        return true
    }
    if (!enabled) return commitSingleSpace()
    val now = SystemClock.uptimeMillis()
    if (previous != null && now - previous.time <= 750 && end == previous.end &&
        before.length >= 2 && before[before.lastIndex - 1].isLetterOrDigit() && before.last() == ' ' &&
        ic.deleteSurroundingText(1, 0)) {
        // Like LatinIME, replace the trailing space without selecting it. Restore it if declined.
        if (ic.commitText(". ", 1)) { gestures.expectedSelection.expect(end + 1, end + 1); return true }
        return ic.commitText(" ", 1)
    }
    if (!commitSingleSpace()) return false
    if (end != null && before.lastOrNull()?.isLetterOrDigit() == true) {
        spaceTap = SpaceTap(end + 1, now)
        gestures.expectedSelection.expect(end + 1, end + 1)
    }
    return true
}

internal fun KeyboardService.beginCursor(): Boolean {
    val ic = currentInputConnection ?: return false
    wordEdit.acceptSwipe()
    val starting = !gestures.movingCursor
    if (starting && !backspace.release(ic)) return false
    if (!gestures.beginCursor(epoch, ic)) return false
    if (!starting) return true
    editing.forgetInput()
    revision++; spaceTap = null; clearSlate()
    return true
}

internal fun KeyboardService.moveCursor(steps: Int, extendSelection: Boolean = false) {
    if (!beginCursor()) return
    val ic = currentInputConnection ?: return
    gestures.moveCursor(epoch, ic, steps, extendSelection)
}

internal fun KeyboardService.finishCursor(cancel: Boolean) {
    if (gestures.finishCursor(epoch, currentInputConnection)) {
        recheckTypingOffer()
        if (!cancel) refreshAfterCursor()
    }
}

private fun KeyboardService.refreshAfterCursor() {
    refreshCase()
    reviseWordAtCursor()
}

internal fun KeyboardService.previewDelete(count: Int) {
    val ic = currentInputConnection ?: return
    gestures.previewDelete(epoch, ic, count, { backspace.release(ic) }) {
        beginDeletionUndo(ic)
        revision++; spaceTap = null; clearSlate()
    }
}

internal fun KeyboardService.finishDelete(commit: Boolean) {
    val connection = currentInputConnection
    var remembered = false
    if (gestures.finishDelete(epoch, connection, commit, remember = canRememberDeletion()) { deletion ->
        playKeySound("⌫")
        if (connection != null && deletion != null) {
            offerSwipeDeletionUndo(connection, deletion)
            remembered = true
        }
    }) refreshCase()
    if (!remembered && editorAction == null && connection != null) resumeDeletionUndo(connection)
}

internal fun KeyboardService.precedingWords(before: String): List<String> {
    val words = ArrayList<String>(3)
    var end = before.length
    repeat(3) {
        val match = russianContextTail.find(before.substring(0, end)) ?: return words.asReversed()
        if (before.length == EditorOps.SWIPE_CONTEXT_LOOKBACK && match.range.first == 0) return words.asReversed()
        words.add(match.groupValues[1])
        end = match.range.first
        if (end == 0 || before[end - 1] !in " \t") return words.asReversed()
    }
    return words.asReversed()
}
