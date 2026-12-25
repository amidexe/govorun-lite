// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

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
    if (!suggestImprovements || !defaultEditAvailable()) return KeyboardContextualEdit.NONE
    return when {
        editing.selection != null -> if (textImprovement.value.eligibleSelection(keyboardEditMinimumForRoute()))
            KeyboardContextualEdit.SELECTED else KeyboardContextualEdit.NONE
        dictatedEditCaret(keyboardEditMinimumForRoute()) != null -> KeyboardContextualEdit.TYPED
        editing.paragraphCaret != null -> KeyboardContextualEdit.TYPED
        else -> KeyboardContextualEdit.NONE
    }
}

internal fun KeyboardService.dictatedEditCaret(minimum: Int) = if (textImprovement.isInitialized())
    textImprovement.value.insertionCaret(minimum) else null

internal fun KeyboardService.startManualEdit() {
    if (!textImprovement.isInitialized()) return
    // A confirmed insertion and its following manual edit use the same visible action.
    // Discard the exact range immediately. The next click still resolves a fresh target.
    if (suggestImprovements && defaultEditAvailable()) {
        dictatedEditCaret(keyboardEditMinimumForRoute())?.let { editing.showParagraph(it) }
    }
    textImprovement.value.clearInsertion()
    if (textImprovement.value.state == KeyboardEditState.READY) return
    editing.clearTypingOffer()
    resetTextImprovement()
}

// A line break or a deletion can be preparation for a paste. Neither renews its deadline.
internal fun dismissesPasteOffer(key: String) = when (key) {
    "↵", "\n", "\r", "\r\n", "⌫" -> false
    else -> true
}

internal fun KeyboardService.noteManualEdit(value: String, connection: InputConnection) {
    if (dismissesPasteOffer(value)) quickPaste.inputCommitted()
    val changed = editing.noteKey(value, defaultEditAvailable()) {
        backspace.ownedCaret(connection) ?: readTypingCaret(connection)
    }
    if (changed) refreshBar()
}

internal fun readTypingCaret(connection: InputConnection): Int? =
    editorSelection(connection)?.let { (start, end) -> end.takeIf { start == end } }

internal fun KeyboardService.continueTypingEdit(delta: Int, caret: Int?) {
    if ((!editing.hasManualInput && editing.paragraphCaret == null) || !defaultEditAvailable()) return
    if (editing.recordTypedEdit(delta, caret)) refreshBar()
    pendingTypedSuggestions = false
    reviseWord = false
    scheduleTypedRefresh()
}

private const val PARAGRAPH_IDLE_MS = 1_200L
private const val PARAGRAPH_WINDOW = MAX_KEYBOARD_PARAGRAPH_EDIT * 2 + 1

internal fun KeyboardService.scheduleTypedRefresh() {
    main.removeCallbacks(refreshParagraphAction)
    if (wantsTypingEditSnapshot() || headerInitialized && header.commandBar.mode == KeyboardCommandMode.Opening)
        main.postDelayed(refreshParagraphAction, PARAGRAPH_IDLE_MS)
    if (!pendingTypedSuggestions && !reviseWord && !backspace.needsRapidConfirmation) return
    main.removeCallbacks(refreshTyped)
    if (pendingTypedSuggestions || reviseWord) main.post(refreshTyped)
    else main.postDelayed(refreshTyped, 60)
}

internal fun KeyboardService.restoreEditorHeader(info: EditorInfo?, opening: Boolean) {
    val editable = !privateMode && isKeyboardToolTextField(info)
    val paragraph = editable && wantsTypingEditSnapshot()
    val window = if (paragraph) PARAGRAPH_WINDOW else 0
    val checkOpening = opening && editable && suggestImprovements && waitingForInitialSettings &&
        header.commandBar.automaticEnabled && !paragraph
    val snapshot = if (editable) currentInputConnection?.let {
        editorSnapshot(it, window, if (checkOpening) 1 else window)
    } else null
    if (editable) {
        val start = snapshot?.let { it.offset + it.selectionStart } ?: info?.initialSelStart ?: -1
        val end = snapshot?.let { it.offset + it.selectionEnd } ?: info?.initialSelEnd ?: -1
        observeSelectionForTextEdit(start, end)
        if (paragraph && snapshot != null) resolveParagraph(snapshot)
    }
    // Never delay an empty field, a manual action or a fresh copy. The normal idle check
    // also releases the fallback if the service fails to deliver its first settings.
    val pending = checkOpening && (snapshot?.let { it.offset > 0 || it.text.isNotEmpty() }
        ?: ((info?.initialSelEnd ?: 0) > 0))
    if (opening) header.commandBar.startInput(pending)
    if (pending || editable && snapshot == null) scheduleTypedRefresh()
}

internal fun KeyboardService.observeSelectionForTextEdit(start: Int, end: Int): Boolean {
    // A collapsed callback may describe an earlier key in the same batch. Reconcile
    // it with the editor before changing a visible action or the width of the strip.
    return editing.observeSelection(start, end, deferCaretChange = true) { currentInputConnection?.let(EditorOps::position) }
}

// A confirmed dictation has its own exact edit range, even if too short for the service.
private fun KeyboardService.wantsTypingEditSnapshot(): Boolean = suggestImprovements && !gestures.movingCursor &&
    gestures.activeDeleteRepeat == null && editing.selection == null && defaultEditAvailable() && dictatedEditCaret(1) == null

internal fun KeyboardService.recheckTypingOffer() {
    editing.forgetInput()
    if (editing.paragraphCaret != null) updateParagraphAction()
}

internal fun KeyboardService.updateParagraphAction() {
    if (!wantsTypingEditSnapshot()) return
    val ic = currentInputConnection ?: return
    val around = editorSnapshot(ic, PARAGRAPH_WINDOW, PARAGRAPH_WINDOW) ?: return
    if (resolveParagraph(around)) refreshBar()
}

private fun KeyboardService.resolveParagraph(around: SurroundingText): Boolean {
    // A delayed paragraph check can run after a temporary selection appeared.
    if (around.offset >= 0) {
        val start = around.offset + around.selectionStart
        val end = around.offset + around.selectionEnd
        if (dictationEditor.isPreviewSelection(start, end) ||
            textImprovement.isInitialized() && textImprovement.value.isPreviewSelection(start, end)) return false
    }
    val caret = KeyboardTextImprovement.paragraphCaretForCorrection(around, keyboardEditMinimumForRoute(),
        minOf(keyboardEditMaximumCharacters, MAX_KEYBOARD_PARAGRAPH_EDIT))
    return editing.showParagraph(caret)
}

internal fun KeyboardService.refreshWordSuggestions() {
    if (!visible || !surfaceInitialized) return
    revision++
    clearSlate(redraw = false)
    refreshBar()
    if (KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(this))) restoreVisibleTypedSuggestions()
}

internal fun KeyboardService.refreshTypedCandidateRow() {
    val palette = renderedPalette
    val offer = suggestions.offer
    if (palette == null || !headerInitialized || !surfaceInitialized || !header.candidateStrip.isShown ||
        voice.active || header.recovering || offer.words.isEmpty() ||
        !KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(this))) {
        refreshBar()
        return
    }
    // The toolbar is already showing candidates. Only the cells need to change.
    header.commandBar.waitingForWords = false
    header.suggestions.interactionsEnabled = true
    header.suggestions.render(offer.wordsForRow(header.suggestions.dynamic), offer.alternateSpelling,
        offer.swipeAlternatives, offer.recommendation,
        hidden = false, palette = palette, unit = header.u,
        rowLiteral = offer.rowLiteral)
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
    floatingKeys?.sync(p)
    keyboardWindowBackground(root, p, surface.compact, floating)
    val show = KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(this))
    header.commandBar.waitingForWords = show &&
        (pendingTypedSuggestions || reviseWord || suggestions.awaitingResult(revision))
    syncClipboard(p)
    // Keep an existing undo icon in place during the next deletion. Do not retain
    // its callback: the replacement snapshot must be verified before it is usable.
    header.holdingRestore = !surface.compact && !privateMode && !voice.active && editorAction == null &&
        deletionUndo.isNotEmpty() && (gestures.previewingDeletion || gestures.activeDeleteRepeat != null) &&
        (header.holdingRestore || header.localAction?.restore == true)
    header.setLocalAction(editorAction)
    val edit = contextualEdit()
    // Finishing a tool action hands the row to Undo once. A later explicit menu
    // tap must still work while the same edit is reversible.
    if (edit == KeyboardContextualEdit.UNDO && header.editMode != edit && header.commandBar.manuallyOpen) {
        header.commandBar.reset(notify = false)
    }
    header.editMode = edit
    val recovery = (RecoveryText.text.isNotEmpty() || canRestoreDictation()) && !password
    val visibleOffer = suggestions.visibleOffer
    header.suggestions.interactionsEnabled = !suggestions.holdingVisibleOffer
    header.recordingBar.bluetoothInput = voice.bluetoothInput
    header.render(p, if (show) visibleOffer.wordsForRow(header.suggestions.dynamic) else emptyList(),
        if (privateMode && status == "Готово") "Приватное поле" else status, voice.phase, password || surface.numeric,
        recovery, surface.compact, visibleOffer.alternateSpelling, visibleOffer.recommendation,
        canSwipeWhileFinishing(), visibleOffer.swipeAlternatives,
        rowLiteral = visibleOffer.rowLiteral)
    voice.updateVolumeAvailability(header.canStartVolumeHold())
    window.window?.let { w ->
        configureKeyboardWindow(w, p.background, header.floating || floatingKeys?.active == true)
    }
    val action = compactEditorAction(currentInputEditorInfo, voice.active)
    val actionChanged = surface.enterAction != action
    surface.enterAction = action
    if (redrawKeys || actionChanged) surface.invalidate()
}

internal fun KeyboardService.onPanelPreferencesChanged(prefs: android.content.SharedPreferences, key: String?) {
    if (KeyboardCommandLayout.isPreference(key) || KeyboardEditingStyles.isPreference(key)) main.post {
        refreshBar()
    }
    if (key == SYMBOL_ROW_ENABLED || key == CUSTOM_SYMBOLS || key == LANDSCAPE_SYMBOLS) main.post {
        if (surfaceInitialized) {
            surface.loadSymbolRow(prefs)
            resize()
        }
    }
    if (key in KeyboardClipboardPreferences.keys) {
        val disabled = key == CLIPBOARD_HISTORY && !prefs.getBoolean(CLIPBOARD_HISTORY, false)
        main.post {
            if (disabled && clipboardHistory.isInitialized()) clipboardHistory.value.disable()
            syncClipboard()
            if (clipboardHistory.isInitialized()) clipboardHistory.value.settingsChanged()
        }
    }
}
