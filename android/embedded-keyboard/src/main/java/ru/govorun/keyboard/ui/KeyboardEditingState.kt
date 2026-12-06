// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.suggestions.canUseSystemDictionary
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import ru.govorun.keyboard.dictation.canRestoreDictation
import ru.govorun.keyboard.dictation.canSwipeWhileFinishing
import ru.govorun.keyboard.editor.*
import ru.govorun.keyboard.*

private fun KeyboardService.contextualEdit(): KeyboardContextualEdit {
    when (toolEditState()) {
        KeyboardEditState.WORKING -> return KeyboardContextualEdit.WORKING
        KeyboardEditState.UNDO -> return KeyboardContextualEdit.UNDO
        KeyboardEditState.REDO -> return KeyboardContextualEdit.REDO
        else -> Unit
    }
    if (!defaultEditAvailable()) return KeyboardContextualEdit.NONE
    return when {
        editing.selection != null -> if (textImprovement.value.eligibleSelection(keyboardEditMinimumForRoute()))
            KeyboardContextualEdit.SELECTED else KeyboardContextualEdit.NONE
        dictatedEditCaret() != null -> KeyboardContextualEdit.TYPED
        editing.paragraphCaret != null -> KeyboardContextualEdit.TYPED
        else -> KeyboardContextualEdit.NONE
    }
}

private fun KeyboardService.dictatedEditCaret() = if (textImprovement.isInitialized())
    textImprovement.value.insertionCaret(keyboardEditMinimumForRoute()) else null

internal fun KeyboardService.startManualEdit() {
    if (!textImprovement.isInitialized()) return
    textImprovement.value.clearInsertion()
    if (textImprovement.value.state == KeyboardEditState.READY) return
    editing.clearTypingOffer()
    resetTextImprovement()
}

internal fun KeyboardService.noteManualEdit(value: String, connection: InputConnection) {
    val changed = editing.noteKey(value, defaultEditAvailable()) {
        backspace.ownedCaret(connection) ?: readTypingCaret(connection)
    }
    if (changed) refreshBar()
}

internal fun readTypingCaret(connection: InputConnection): Int? =
    editorSelection(connection)?.let { (start, end) -> end.takeIf { start == end } }

internal fun KeyboardService.continueTypingEdit(delta: Int, caret: Int?) {
    if (!editing.hasManualInput || !defaultEditAvailable()) return
    if (editing.recordTypedEdit(delta, caret)) refreshBar()
    pendingTypedSuggestions = false
    reviseWord = false
    scheduleTypedRefresh()
}

internal fun KeyboardService.scheduleTypedRefresh() {
    if (!pendingTypedSuggestions && !wantsTypingEditSnapshot() && !backspace.needsRapidConfirmation) return
    main.removeCallbacks(refreshTyped)
    if (pendingTypedSuggestions || reviseWord) main.post(refreshTyped)
    else main.postDelayed(refreshTyped, 60)
}

internal fun KeyboardService.restoreSelectionForTextEdit(info: EditorInfo?) {
    if (privateMode || !isKeyboardToolTextField(info)) return
    // After the panel resizes, some editors restart with the previous caret in EditorInfo.
    val range = currentInputConnection?.let(::editorSelection)
    observeSelectionForTextEdit(range?.first ?: info?.initialSelStart ?: -1, range?.second ?: info?.initialSelEnd ?: -1)
}

internal fun KeyboardService.observeSelectionForTextEdit(start: Int, end: Int): Boolean {
    return editing.observeSelection(start, end) { currentInputConnection?.let(EditorOps::position) }
}

internal fun KeyboardService.wantsTypingEditSnapshot(): Boolean = !gestures.movingCursor && gestures.activeDeleteRepeat == null &&
    editing.selection == null && defaultEditAvailable()

internal fun KeyboardService.observeTypedParagraph(around: SurroundingText?) {
    val caret = around?.let {
        KeyboardTextImprovement.paragraphCaretForCorrection(it, keyboardEditMinimumForRoute(),
            minOf(keyboardEditMaximumCharacters, MAX_KEYBOARD_PARAGRAPH_EDIT))
    }
    if (editing.showParagraph(caret)) refreshBar()
}

internal fun KeyboardService.refreshBar() {
    if (!headerInitialized || !surfaceInitialized) return
    val shortBottom = KeyboardGeometry.landscape(resources)
    val compactUndocked = compactDockIsMovable(shortBottom)
    val floating = surface.compact && (compactUndocked || shortBottom)
    if (header.setFloatingDock(floating, compactUndocked, shortBottom)) {
        root.requestApplyInsets()
    }
    val toolOpen = toolPane?.visibility == android.view.View.VISIBLE
    surface.emojiToolbarHeight = header.rowHeight
    header.visibility = when {
        toolOpen -> android.view.View.INVISIBLE
        surface.emoji -> android.view.View.GONE
        else -> android.view.View.VISIBLE
    }
    val p = Appearance.palette(this)
    val redrawKeys = renderedPalette != p
    renderedPalette = p
    keyboardWindowBackground(root, p, surface.compact, floating)
    val show = Appearance.prefs(this).getBoolean(KeyboardPreferences.SUGGESTIONS, true)
    syncClipboard(p)
    header.setLocalAction(editorAction)
    header.editMode = contextualEdit()
    header.inlineAutofill.show(inlineAutofillSuggestions)
    val recovery = (RecoveryText.text.isNotEmpty() || canRestoreDictation()) && !password
    val canShowDictionaryAction = show && visible && !surface.compact && !surface.numeric && !surface.emoji &&
        canUseSystemDictionary() && !voice.active && !recovery && header.editMode != KeyboardContextualEdit.SELECTED
    val dictionaryWord = suggestions.offer.dictionaryWord?.takeIf { canShowDictionaryAction && it.revision == revision }
    if (canShowDictionaryAction &&
        Appearance.prefs(this).getBoolean(KeyboardPreferences.TYPED_SUGGESTIONS, true) &&
        backspace.supportsWords(currentInputEditorInfo, password)) {
        inlineSpellingLanguage = if (surface.russian) "ru" else "en"
    } else inlineSpellingLanguage = null
    header.render(p, if (show) suggestions.offer.words else emptyList(),
        if (privateMode && status == "Готово") "Приватное поле" else status, voice.phase, password || surface.numeric,
        recovery, surface.compact, suggestions.offer.alternateSpelling, suggestions.offer.recommendation,
        canSwipeWhileFinishing(), suggestions.offer.swipeAlternatives,
        dictionaryWord = dictionaryWord?.text, showAddWord = dictionaryWord?.showDirectly == true)
    voice.updateVolumeAvailability(header.canStartVolumeHold())
    window.window?.let { w ->
        configureKeyboardWindow(w, p.background, header.floating)
    }
    val action = compactEditorAction(currentInputEditorInfo, voice.active)
    val actionChanged = surface.enterAction != action
    surface.enterAction = action
    if (redrawKeys || actionChanged) surface.invalidate()
}
