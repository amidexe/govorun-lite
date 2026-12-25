// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.text.InputType
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.dictation.confirmKeptDictation
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.EditorOps
import ru.govorun.keyboard.KeyboardLayout
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.RecoveryText
import ru.govorun.keyboard.isKeyboardLookup
import ru.govorun.keyboard.TABLET_CAPS_LOCK
import ru.govorun.keyboard.TABLET_CURSOR_LEFT
import ru.govorun.keyboard.TABLET_CURSOR_RIGHT
import ru.govorun.keyboard.suggestions.AcceptedCandidate
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.noteManualEdit
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.scheduleTypedRefresh
import ru.govorun.keyboard.ui.startManualEdit

internal fun KeyboardService.preferredKeyAtBoundary(letter: Char): Char? {
    val prefix = currentInputConnection?.let(backspace::typedBoundaryPrefix) ?: return null
    return typedSuggestions.boundaryCorrection.preferredBoundaryKey(surface.keyboardLayout.tag, prefix, letter)
}

internal fun KeyboardService.englishSpaceBias(letter: Char): Float {
    val prefix = currentInputConnection?.let(backspace::typedBoundaryPrefix) ?: return 0f
    return typedSuggestions.boundaryCorrection.englishSpaceBias(prefix, letter)
}

internal fun KeyboardService.suppressGlobeTap(downTime: Long): Boolean =
    currentInputConnection?.let { backspace.justTypedLetter(it, downTime) } == true

internal fun KeyboardService.toggleKeyboardLanguage() {
    val next = surface.keyboardLayout.next()
    applyKeyboardLanguage(next)
    keyboardLanguages.select(next)
}

internal fun KeyboardService.applyKeyboardLanguage(layout: KeyboardLayout) {
    if (!surfaceInitialized) return
    val language = layout.tag
    if (currentInputEditorInfo?.let { KeyboardTextContext.allowsTypedCorrection(it.inputType) } == true) {
        typedSuggestions.activateLanguage(language)
    } else typedSuggestions.prepareAutoCorrection(language)
    if (surface.keyboardLayout == layout) return
    backspace.release(currentInputConnection)
    surface.keyboardLayout = layout
    Appearance.prefs(this).edit().putString(KeyboardLayout.PREFERENCE, language).apply()
    revision++
    queuedSwipes.clear()
    clearSlate()
    refreshCase()
    resize()
    restoreVisibleTypedSuggestions()
}

internal fun KeyboardService.resize() {
    surface.requestLayout()
    surface.rebuild()
    root.requestApplyInsets()
    refreshBar()
    scheduleSwipePreparation()
}

internal fun KeyboardService.refreshCase() {
    if (!surfaceInitialized || gestures.activeDeleteRepeat != null) return
    val prefs = Appearance.prefs(this)
    val automatic = !password && prefs.getBoolean(KeyboardPreferences.CAPITALS, true) &&
        automaticCaseAtCaret()
    surface.updateCase(capsLock || shift || automatic, capsLock)
}

internal fun KeyboardService.scheduleHeaderRefresh() {
    if (headerRefreshScheduled) return
    headerRefreshScheduled = true
    android.view.Choreographer.getInstance().postFrameCallback {
        headerRefreshScheduled = false
        if (visible) refreshBar()
    }
}

private fun KeyboardService.automaticCaseAtCaret(): Boolean {
    val type = currentInputEditorInfo?.inputType ?: return false
    if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
    if (type and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0) return true
    val modes = type and (InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
    if (modes == 0) return false
    val connection = currentInputConnection ?: return false
    if (!backspace.confirmedFreshPrefix(connection).isNullOrEmpty()) return false
    val automatic = connection.getCursorCapsMode(modes) or pendingPunctuationCaps(connection, modes)
    if (automatic == 0) return false
    if (!surface.russian || automatic and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 ||
        isKeyboardLookup(currentInputEditorInfo) || KeyboardTextContext.isAddressField(type)) return true
    val before = connection.getTextBeforeCursor(RussianAbbreviations.LOOKBACK, 0) ?: return true
    return !RussianAbbreviations.keepsLowercase(before)
}

internal fun KeyboardService.resetShift() {
    capsLock = false
    shift = false
    shiftTime = 0L
}

internal fun KeyboardService.pressShift(longPress: Boolean = false) {
    if (capsLock) {
        resetShift()
        refreshCase()
        return
    }
    val now = SystemClock.uptimeMillis()
    capsLock = longPress || (shiftTime != 0L && now - shiftTime < 350L)
    shift = !capsLock && !surface.upper
    shiftTime = if (capsLock) 0L else now
    surface.updateCase(capsLock || shift, capsLock)
}

internal fun KeyboardService.holdShift(): Boolean {
    if (!visible) return false
    val ic = currentInputConnection ?: return false
    keyInBatch("⇧", ic, shiftHeld = true)
    return true
}

// Group a key's composing/selection/text mutations, including nested composer batches.
// See InputConnection.beginBatchEdit: intermediate selection callbacks cause flicker.
internal fun KeyboardService.key(value: String) {
    val ic = currentInputConnection ?: return
    if (voice.active && (value == "↵" || value == "⌫")) {
        editRecordingField(value)
        return
    }
    // A DEL key queued at the start of the field could arrive after Undo has reinserted text.
    if (value == "⌫" && deletionUndo.lastOrNull()?.caret == 0 && editorAction?.isCurrent?.invoke() == true) return
    val editsText = when (value) {
        "Язык", "АБВ", "?123", "!?#", "=\\<", "Цифры", "Эмодзи", "⇧" -> false
        TABLET_CAPS_LOCK, TABLET_CURSOR_LEFT, TABLET_CURSOR_RIGHT -> false
        else -> true
    }
    if (!editsText) {
        wordEdit.acceptSwipe()
        keyInBatch(value, ic)
        return
    }
    // The candidate buttons stay in place until the debounced suggestions arrive.
    // Most letters change only the editor and key casing, with nothing to repaint in the header.
    val headerChanged = status != "Готово" || voice.active || editorAction != null ||
        editing.selection != null || suggestions.offer.recommendation != null || suggestions.offer.alternateSpelling != null ||
        suggestions.offer.swipeAlternatives.isNotEmpty() ||
        dictationEditor.hasInsertion || RecoveryText.text.isNotEmpty() ||
        (headerInitialized && header.editMode == KeyboardContextualEdit.TYPED && editing.paragraphCaret == null)
    val continuingDeletion = value == "⌫" && deletionUndo.isNotEmpty()
    if (continuingDeletion) beginDeletionUndo(ic)
    if (value == "⌫") dictationEditor.forgetLearning() else confirmKeptDictation(ic)
    startManualEdit()
    RecoveryText.clear()
    dictationEditor.forgetInsertion()
    try {
        val digitEnd = if (KeyboardTextContext.isSingleDigit(value) && learningAllowed())
            EditorOps.position(ic)?.takeIf { it.first == it.second }?.first?.plus(if (wordEdit.needsSeparator) 2 else 1) else null
        var accepted = false
        ru.govorun.input.EditorCommands.batch(ic) {
            keyInBatch(value, ic, headerChanged = headerChanged) {
                accepted = true
                // endBatchEdit can synchronously report the caret moved by this key.
                noteManualEdit(value, ic)
            }
        }
        if (value == "⌫" && deletionCandidate != null) finishDeletionUndo()
        if (continuingDeletion && editorAction == null) finishFollowingDeletion(ic)
        typedDigit = if (accepted && digitEnd != null) AcceptedCandidate(ic, digitEnd, value) else null
        if (accepted) {
            // Read the editor's final caret after endBatchEdit, including replacements and spacing.
            if (voice.canEditRecordingField) dictationTarget?.recordEditorEdit(ic)
            if (typedDigit != null && !surface.compact) pendingTypedSuggestions = true
            scheduleTypedRefresh()
        }
        if (value.singleOrNull()?.isLetter() == true) prepareTypedBoundary(ic)
        else typedSuggestions.boundaryCorrection.discardBoundary()
    }
    finally {
        if (visible && currentInputConnection === ic) {
            if (value.singleOrNull()?.isLetter() == true && backspace.ownsWord(ic)) {
                // In a word, only the all-characters flag requests automatic capitals.
                val automatic = ((currentInputEditorInfo?.inputType ?: 0) and
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0 &&
                    Appearance.prefs(this).getBoolean(KeyboardPreferences.CAPITALS, true)
                surface.updateCase(capsLock || shift || automatic, capsLock)
            } else refreshCase()
        }
    }
}
