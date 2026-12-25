// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.EditorOps
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardService.SpaceTap
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.TABLET_CAPS_LOCK
import ru.govorun.keyboard.TABLET_CURSOR_LEFT
import ru.govorun.keyboard.TABLET_CURSOR_RIGHT
import ru.govorun.keyboard.TABLET_TAB
import ru.govorun.keyboard.isKeyboardLookup
import ru.govorun.keyboard.suggestions.*
import ru.govorun.keyboard.ui.LITERAL_KEY
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.isTemplateAliasCharacter
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.resetTools
import ru.govorun.keyboard.ui.scheduleTypedRefresh

internal fun KeyboardService.keyInBatch(value: String, ic: android.view.inputmethod.InputConnection,
    shiftHeld: Boolean = false, headerChanged: Boolean = true, onAccepted: () -> Unit = {}) {
    val keyStartedAt = SystemClock.uptimeMillis()
    if (value != TABLET_CURSOR_LEFT && value != TABLET_CURSOR_RIGHT) header.resetTools()
    val letter = !surface.isSymbolPage && value.singleOrNull()?.isLetter() == true
    val wordContinues = letter || surface.russian && (value == "-" || value == "–")
    if (value != "⇧" && (value != "⌫" || deletionUndo.isEmpty())) clearEditorAction()
    // The word, its right boundary and the selection come from the same pre-edit snapshot.
    val boundary = if (value == "Пробел" && !password && backspace.ownsWord(ic))
        ru.govorun.input.EditorCommands.surrounding(ic, 128, 128) else null
    val typedBeforeSpace = boundary?.let { backspace.typedBeforeSpace(ic, it) }
    val submitAction = if (value == "↵") enterEditorAction() else null
    val wordFinished = value == "Пробел" || value == "↵" || value.length == 1 && value[0] in ".,!?;:…"
    val literal = value.startsWith(LITERAL_KEY)
    val punctuation = if (literal) null else punctuationEdit(value, ic)
    val deferredSpace = letter && pendingPunctuationContext(ic) != null
    val snapshot = punctuation?.snapshot ?: boundary
    val observation = if (wordFinished) observeTypedWord(ic, snapshot, allowNumberedLabel = value == "Пробел" || value == "↵") else null
    val correction = if (literal) null else correctTypedWord(value, ic, snapshot, punctuation?.text)
    if (correction == null && value != "⇧" && value != "⌫" && !letter && !backspace.release(ic)) return
    val restored = if (value == "⌫") lastAutoCorrection?.takeIf { it.first == revision }
        ?.second?.takeIf { it.restore(ic) } else null
    val restoreCorrection = restored != null
    lastAutoCorrection = null
    if (restored != null) {
        reviewableCorrections.remove(restored)
        // Backspace only undoes this occurrence. Choosing a suggestion is a learning signal.
        historyLearning.cancel(surface.keyboardLayout.tag, restored.corrected)
    }
    val rapidPrefix = if (letter && !wordEdit.needsSeparator && wordEdit.replacement == null)
        backspace.rapidPrefix(ic, surface.typingTapTime) else null
    val beforeEdit = if (restoreCorrection) null else beforeHistoryEdit(ic, deletion = value == "⌫",
        letters = letter, beforeEdit = boundary.takeIf { correction == null }, rapidPrefix = rapidPrefix)
    playKeySound(value)
    val previousSpace = spaceTap
    if (value != "⇧") {
        spaceTap = null
        if (value != "Пробел") gestures.expectedSelection.reset()
    }
    var replacement=wordEdit.replacement?.takeIf { validReplacement(it,ic) }
    wordEdit.replacement=replacement
    val feedback=replacement?.takeIf { it.text.isNotEmpty() && value in listOf("Пробел","↵",".",",","!","?",";",":") }
    val feedbackContext = feedback?.let { personalContext(ic, it.text) }
    if(feedback!=null) {wordEdit.replacement=null;replacement=null}
    var accepted=false
    var deletedSelection: String? = null
    if(value!="⇧") shiftTime=0
    val mayEndWord = value == "Пробел" || value == "⌫"
    pendingTypedSuggestions = !surface.compact && (wordContinues || mayEndWord) &&
        KeyboardTextContext.allowsWordStrip(currentInputEditorInfo?.inputType ?: 0) &&
        KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(this))
    revision++
    if (correction != null) {
        trackCorrection(correction, value)
        gestures.expectedSelection.expect(correction.end, correction.end)
    }
    when (value) {
        "Язык" -> { toggleKeyboardLanguage(); return }
        "АБВ" -> {
            surface.compact = false; surface.emoji = false; surface.page = KeyboardPage.LETTERS; surface.numericKeyboard = null; resize()
            if (typedDigit?.connection === ic) {
                pendingTypedSuggestions = true
                scheduleTypedRefresh()
            }
            return
        }
        "?123" -> {
            val preferNumbers = Appearance.prefs(this).getBoolean(KeyboardPreferences.SYMBOLS_PREFER_NUMBERS, false)
            surface.page = if (surface.page == KeyboardPage.LETTERS && preferNumbers) KeyboardPage.NUMBER_PAD
                else KeyboardPage.SYMBOLS
            resize()
            return
        }
        "=\\<" -> { surface.page = KeyboardPage.MORE_SYMBOLS; resize(); return }
        "!?#", "Цифры" -> {
            val preferNumbers = value == "Цифры"
            Appearance.prefs(this).edit().putBoolean(KeyboardPreferences.SYMBOLS_PREFER_NUMBERS, preferNumbers).apply()
            surface.page = if (preferNumbers) KeyboardPage.NUMBER_PAD else KeyboardPage.SYMBOLS
            resize()
            return
        }
        "Эмодзи" -> { surface.emoji = true; surface.compact = false; resize(); return }
        "⇧" -> {
            if (shiftHeld || !cycleSelectionCase(ic)) pressShift(shiftHeld)
            return
        }
        TABLET_CAPS_LOCK -> { pressShift(longPress = true); return }
        TABLET_CURSOR_LEFT, TABLET_CURSOR_RIGHT -> {
            clearSlate()
            val keyCode = if (value == TABLET_CURSOR_LEFT) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            EditorOps.sendEditingKey(ic, keyCode)
            return
        }
        TABLET_TAB -> {
            clearSlate()
            val editor = currentInputEditorInfo
            when {
                (editor?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_NEXT -> {
                    if (!ic.performEditorAction(EditorInfo.IME_ACTION_NEXT)) EditorOps.sendEditingKey(ic, KeyEvent.KEYCODE_TAB)
                    return
                }
                (editor?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 -> accepted = ic.commitText(TABLET_TAB, 1)
                else -> { EditorOps.sendEditingKey(ic, KeyEvent.KEYCODE_TAB); return }
            }
        }
        "⌫" -> {
            val undone = if (restoreCorrection || surface.compact) null else {
                wordEdit.undoSwipe(ic, epoch, ::learningAllowed) {
                    clearSlate(keepCandidates = pendingTypedSuggestions, redraw = false)
                    backspace.release(ic)
                }
            }
            if (undone != null) {
                accepted = undone
            } else {
                clearSlate(keepCandidates = pendingTypedSuggestions, redraw = false)
                val markWord = !surface.compact && !password && backspace.supportsWords(currentInputEditorInfo, false)
                val selection = editing.selection != null || beforeEdit?.let { it.selectionStart != it.selectionEnd } == true
                if (!restoreCorrection && canRememberDeletion() && (selection || beforeEdit == null)) {
                    deletedSelection = KeyboardDeletionSnapshot.captureSelection(ic, selection)
                }
                accepted = restoreCorrection || backspace.deleteCharacter(ic, markWord, currentInputEditorInfo)
                if (accepted && replacement != null && replacement.text.isNotEmpty()) {
                    wordEdit.replacement = replacement.copy(text = replacement.text.dropLast(1),
                        learnedText = replacement.learnedText.dropLast(1)).takeIf { validReplacement(it, ic) }
                }
            }
        }
        "↵" -> {
            clearSlate()
            accepted = submitAction?.let(ic::performEditorAction) ?: (correction != null || commitLineBreak(ic, beforeEdit))
        }
        "Пробел" -> { clearSlate(keepCandidates=pendingTypedSuggestions, redraw=false); accepted=if (correction == null) commitSpace(ic, previousSpace, boundary, typedBeforeSpace) else {
            if (KeyboardPreferences.doubleSpacePeriod(Appearance.prefs(this)))
                spaceTap = SpaceTap(correction.end, SystemClock.uptimeMillis())
            true
        } }
        else -> {
            val separator = !deferredSpace && wordEdit.needsSeparator && value.firstOrNull()?.isLetterOrDigit() == true
            val continuing = replacement != null && letter
            val replacementPrefix=if(continuing && !replacement!!.prefixInserted) replacement.prefix else ""
            val userCase=shift||capsLock
            val typed = when {
                literal -> value.substring(1)
                surface.upper && !surface.isSymbolPage -> value.uppercase()
                else -> value
            }
            clearSlate(keepReplacement=continuing, keepCandidates=pendingTypedSuggestions, redraw=false)
            val formatted = correction == null && punctuation?.commit(ic) == true
            if (formatted) punctuation?.next?.let { gestures.expectedSelection.expect(it, it) }
            if (punctuation?.spaceBeforeNextLetter == true && (formatted || correction != null)) {
                spaceTap = SpaceTap(correction?.end ?: punctuation.next, SystemClock.uptimeMillis(), punctuation.text.first())
            }
            accepted = if (literal) ic.commitText(typed, 1)
            else correction != null || formatted || backspace.type(
                ic, (if (separator) " " else "") + replacementPrefix + typed,
                !password && (backspace.supportsWords(currentInputEditorInfo, false) ||
                    letter && KeyboardTextContext.isAddressField(currentInputEditorInfo?.inputType ?: 0)),
                surface.tapNeighbor, surface.tapOptions, surface.typingTapTime, inBatch = true,
                beforeEdit = beforeEdit, rapid = rapidPrefix != null, spaceBefore = deferredSpace,
            )
            if (accepted && surface.isSymbolPage && !surface.emoji && !surface.numeric) surface.hasTypedSymbol = true
            if(continuing)wordEdit.replacement=if(accepted) replacement!!.copy(text=replacement.text+typed,
                learnedText=replacement.learnedText+(if(userCase)typed else value),prefixInserted=true)
                .takeIf { it.text.length<=32 && validReplacement(it,ic) } else null
            if (!capsLock) shift = false
        }
    }
    if (accepted && feedback != null) rememberWord(feedback.language, feedback.learnedText, feedback.baseline, explicit = true, safeContext = feedbackContext)
    if (accepted && observation != null && correction == null && feedback == null) rememberTypedWord(observation)
    if (accepted && submitAction != null && learningAllowed()) finishSentLearning(ic)
    if (accepted && value != "⇧") {
        if (editorAction?.restore == true) clearEditorAction()
        deletedSelection?.let { deletionCandidate = ic to it }
        if (value.singleOrNull()?.isTemplateAliasCharacter() == true) scheduleAlias(ic)
    }
    if (accepted && wordContinues && pendingTypedSuggestions) pendingTypedKey = revision to keyStartedAt
    if (accepted) { inputMeter.key(value, value == "↵" && enterEditorAction() != null, restoreCorrection); onAccepted() }
    status="Готово"
    if (accepted && surface.hasTypedSymbol && (value == "Пробел" || value == "↵")) {
        surface.page = KeyboardPage.LETTERS
        resize()
    } else if (accepted && pendingTypedSuggestions && (wordContinues || value == "Пробел")) {
        // The current strip remains visible until its replacement is available.
        if (headerChanged) scheduleHeaderRefresh()
    } else refreshBar()
}

private fun KeyboardService.commitLineBreak(ic: InputConnection, beforeEdit: SurroundingText?): Boolean {
    if (!backspace.supportsWords(currentInputEditorInfo, password)) return ic.commitText("\n", 1)
    // Replacing a selection places the caret one character after its left edge.
    // Acknowledge this edit so the keyboard skips revising the word to the right.
    val start = beforeEdit?.takeIf { it.offset >= 0 }?.let {
        it.offset + minOf(it.selectionStart, it.selectionEnd)
    } ?: editorSelection(ic)?.let { (a, b) -> minOf(a, b) }
    if (!ic.commitText("\n", 1)) return false
    if (start != null) gestures.expectedSelection.expect(start + 1, start + 1)
    return true
}

private fun KeyboardService.trackCorrection(correction: ru.govorun.input.WordComposition.Correction, key: String) {
    // Deleting the space keeps the spelling. The original remains reviewable at the word.
    if (key != "Пробел") lastAutoCorrection = revision to correction
    if (privateMode || !KeyboardTextContext.allowsPersonalLearning(currentInputEditorInfo)) return
    if (reviewableCorrections.size == 8) reviewableCorrections.removeFirst()
    reviewableCorrections.addLast(correction)
}

internal fun KeyboardService.resetCorrectionHistory() {
    lastAutoCorrection = null
    reviewableCorrections.clear()
}

private fun KeyboardService.enterEditorAction(): Int? {
    val options = currentInputEditorInfo?.imeOptions ?: return null
    val action = options and EditorInfo.IME_MASK_ACTION
    return action.takeIf {
        it != EditorInfo.IME_ACTION_NONE && it != EditorInfo.IME_ACTION_UNSPECIFIED &&
            options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0
    }
}

private fun KeyboardService.correctTypedWord(value: String, ic: InputConnection, beforeEdit: SurroundingText?,
    punctuation: String?): ru.govorun.input.WordComposition.Correction? {
    val editor = currentInputEditorInfo ?: return null
    val address = KeyboardTextContext.isAddressField(editor.inputType)
    val delimiter = KeyboardTextContext.correctionDelimiter(value,
        if (value == "↵") enterEditorAction() else null, address, punctuation) ?: return null
    val spellingOnly = KeyboardTextContext.spellingOnly(editor.inputType)
    if (spellingOnly && value != "Пробел" &&
        editor.inputType and InputType.TYPE_MASK_VARIATION != InputType.TYPE_TEXT_VARIATION_NORMAL) return null
    val isolatedWord = address || spellingOnly || isKeyboardLookup(editor)
    val language = surface.keyboardLayout.tag
    if (value == "Пробел" && beforeEdit != null && !isolatedWord && !surface.compact &&
        wordEdit.replacement == null && canUseSystemDictionary() &&
        KeyboardTextContext.allowsTypedCorrection(editor.inputType)) {
        val dictionary = systemWords(language)
        val before = beforeEdit.text.subSequence(0, beforeEdit.selectionEnd).toString()
        val shortcut = dictionary.shortcutAtEnd(before)
        val expansion = shortcut?.let(dictionary::shortcutExpansion)
        if (shortcut != null && expansion != null && expansion != shortcut) {
            return backspace.correct(ic, delimiter, shortcut.length..shortcut.length, beforeEdit) { input ->
                expansion.takeIf { input.word == shortcut }
            }
        }
    }
    val allowCorrection = typedCorrectionEnabled()
    val dictionary = systemWords(language)
    val offer = suggestions.offer
    val requireVisible = language == "ru" && !isolatedWord && KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(this))
    val shown = if (requireVisible) offer.recommendation?.takeIf(header.suggestions::showsReplacement) else null
    val completion = shown?.takeIf { value == "Пробел" && typedSpaceCompletionEnabled() }
    if (!allowCorrection && completion == null) return null
    val personalize = learningAllowed()
    val profanity = Appearance.prefs(this).getBoolean(KeyboardPreferences.PROFANITY, true)
    return backspace.correct(ic, delimiter, correctionLengths(language), beforeEdit, rangeAllowed = { text, start, end ->
        !isolatedWord || KeyboardTextContext.isQueryWord(text, start, end)
    }) { input ->
        val replacement = when {
            dictionary.protects(input.word) -> null
            completion != null && offer.spaceCompletion == input -> offer.shownReplacement(input, completion)
            !allowCorrection || requireVisible && offer.shownReplacement(input, shown) == null -> null
            else -> typedSuggestions.boundaryCorrection.commitBoundary(language, input, personalize, profanity,
                space = value == "Пробел", system = dictionary)
                ?.takeIf { !requireVisible || it == shown }
        }
        replacement?.takeUnless { spellingOnly && !it.all(Char::isLetter) ||
            personalize && KeyboardLearning.ignored(this, it) }
    }?.also { correction ->
        if (correction.corrected.any(Char::isWhitespace)) discardCorrectedJoin(language, correction.original)
    }
}

internal fun KeyboardService.prepareTypedBoundary(ic: InputConnection) {
    if (!typedCorrectionEnabled()) { typedSuggestions.boundaryCorrection.discardBoundary(); return }
    val language = surface.keyboardLayout.tag
    val input = backspace.typedEvidence(ic) ?: run { typedSuggestions.boundaryCorrection.discardBoundary(); return }
    val dictionary = systemWords(language)
    if (dictionary.protects(input.word)) { typedSuggestions.boundaryCorrection.discardBoundary(); return }
    if (input.word.length !in correctionLengths(language)) { typedSuggestions.boundaryCorrection.discardBoundary(); return }
    typedSuggestions.boundaryCorrection.prepareBoundary(language, if (language == "ru") input else input.copy(history = emptyList()),
        learningAllowed(),
        Appearance.prefs(this).getBoolean(KeyboardPreferences.PROFANITY, true), dictionary)
}

private fun KeyboardService.correctionLengths(language: String) = if (language == "ru") 1..64 else 3..24

internal fun KeyboardService.supportsTypedCorrections(): Boolean {
    if (surface.compact || password || wordEdit.replacement != null) return false
    val editor = currentInputEditorInfo ?: return false
    return KeyboardTextContext.allowsSpelling(editor.inputType)
}

internal fun KeyboardService.preferAdjacentLetter(hit: Char, adjacent: Char, inset: Float): Boolean {
    if (password || shift || capsLock || wordEdit.replacement != null ||
        !Appearance.prefs(this).getBoolean(KEY_AUTO_CORRECT, true)) return false
    val prefix = currentInputConnection?.let(backspace::adjacentLetterPrefix) ?: return false
    return typedSuggestions.boundaryCorrection.prefersAdjacent(surface.keyboardLayout.tag,
        prefix, hit, adjacent, inset)
}

internal fun KeyboardService.typedCorrectionEnabled() =
    supportsTypedCorrections() && Appearance.prefs(this).getBoolean(KEY_AUTO_CORRECT, true)

internal fun KeyboardService.typedSpaceCompletionEnabled() =
    surface.russian && supportsTypedCorrections() &&
        !KeyboardTextContext.spellingOnly(currentInputEditorInfo?.inputType ?: 0) && Appearance.prefs(this).let {
        KeyboardPreferences.suggestsWhileTyping(it) && it.getBoolean(KEY_SPACE_COMPLETION, false)
    }
