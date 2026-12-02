// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardService.SpaceTap
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.isKeyboardLookup
import ru.govorun.keyboard.suggestions.*
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.isTemplateAliasCharacter
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.resetTools
import ru.govorun.keyboard.ui.scheduleTypedRefresh

internal fun KeyboardService.keyInBatch(value: String, ic: android.view.inputmethod.InputConnection,
    shiftHeld: Boolean = false, letterHeaderChanged: Boolean = true, onAccepted: () -> Unit = {}) {
    header.resetTools()
    resumeCaseAfterSpaceDrag(value.singleOrNull()?.isLetter() == true)
    if (value != "⇧" && (value != "⌫" || editorAction?.restore != true)) clearEditorAction()
    // The word, its right boundary and the selection come from the same pre-edit snapshot.
    val boundary = if (value == "Пробел" && !password && backspace.ownsWord(ic))
        ru.govorun.input.EditorCommands.surrounding(ic, 128, 128) else null
    val submitAction = if (value == "↵") enterEditorAction() else null
    val wordFinished = value == "Пробел" || value == "↵" || value.length == 1 && value[0] in ".,!?;:…"
    val observation = if (wordFinished) observeTypedWord(ic, boundary, allowNumberedLabel = value == "Пробел" || value == "↵") else null
    val correction = correctTypedWord(value, ic, boundary)
    if (correction == null && value != "⇧" && value != "⌫" &&
        !(value.length == 1 && value[0].isLetter()) && !backspace.release(ic)) return
    val restored = if (value == "⌫") lastAutoCorrection?.takeIf { it.first == revision }
        ?.second?.takeIf { it.restore(ic) } else null
    val restoreCorrection = restored != null
    lastAutoCorrection = null
    if (restored != null) {
        reviewableCorrections.remove(restored)
        // Backspace only undoes this occurrence. Choosing a suggestion is a learning signal.
        historyLearning.cancel(if (surface.russian) "ru" else "en", restored.corrected)
    }
    val letter = value.singleOrNull()?.isLetter() == true
    val rapidPrefix = if (letter && !wordEdit.needsSeparator && wordEdit.replacement == null)
        backspace.rapidPrefix(ic, surface.typingTapTime) else null
    val beforeEdit = if (restoreCorrection) null else beforeHistoryEdit(ic, deletion = value == "⌫",
        letters = letter, beforeEdit = boundary.takeIf { correction == null }, rapidPrefix = rapidPrefix)
    playKeySound(value)
    val previousSpace = spaceTap
    spaceTap = null
    if (value != "Пробел") gestures.expectedSelection.reset()
    var replacement=wordEdit.replacement?.takeIf { validReplacement(it,ic) }
    wordEdit.replacement=replacement
    val feedback=replacement?.takeIf { it.text.isNotEmpty() && value in listOf("Пробел","↵",".",",","!","?",";",":") }
    val feedbackContext = feedback?.let { personalContext(ic, it.text) }
    if(feedback!=null) {wordEdit.replacement=null;replacement=null}
    var accepted=false
    if(value!="⇧") shiftTime=0
    pendingTypedSuggestions=!surface.compact && ((value.length==1 && value[0].isLetter()) || value in listOf("Пробел", "⌫")) &&
        Appearance.prefs(this).getBoolean(KeyboardPreferences.TYPED_SUGGESTIONS, true) && Appearance.prefs(this).getBoolean(KeyboardPreferences.SUGGESTIONS, true)
    revision++
    if (correction != null) {
        trackCorrection(correction)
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
        "?123", "!?#" -> { surface.page = KeyboardPage.SYMBOLS; resize(); return }
        "=\\<" -> { surface.page = KeyboardPage.MORE_SYMBOLS; resize(); return }
        "Цифры" -> { surface.page = KeyboardPage.NUMBER_PAD; resize(); return }
        "Эмодзи" -> { surface.emoji = true; surface.compact = false; resize(); return }
        "⇧" -> { pressShift(shiftHeld); return }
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
                accepted = restoreCorrection || backspace.deleteCharacter(ic, markWord)
                if (accepted && replacement != null && replacement.text.isNotEmpty()) {
                    wordEdit.replacement = replacement.copy(text = replacement.text.dropLast(1),
                        learnedText = replacement.learnedText.dropLast(1)).takeIf { validReplacement(it, ic) }
                }
            }
        }
        "↵" -> {
            clearSlate()
            accepted = submitAction?.let(ic::performEditorAction) ?: (correction != null || ic.commitText("\n", 1))
        }
        "Пробел" -> { clearSlate(keepCandidates=pendingTypedSuggestions, redraw=false); accepted=if (correction == null) commitSpace(ic, previousSpace, boundary) else {
            if (KeyboardPreferences.doubleSpacePeriod(Appearance.prefs(this)))
                spaceTap = SpaceTap(correction.end, SystemClock.uptimeMillis())
            true
        } }
        else -> {
            val separator = wordEdit.needsSeparator && value.firstOrNull()?.isLetterOrDigit() == true
            val continuing=replacement!=null && value.length==1 && value[0].isLetter()
            val replacementPrefix=if(continuing && !replacement!!.prefixInserted) replacement.prefix else ""
            val upper = surface.upper
            val userCase=shift||capsLock
            val typed=if(upper)value.uppercase() else value
            clearSlate(keepReplacement=continuing, keepCandidates=pendingTypedSuggestions, redraw=false)
            accepted=correction != null || backspace.type(ic, (if(separator) " " else "")+replacementPrefix+typed, !password && backspace.supportsWords(currentInputEditorInfo, false), surface.tapNeighbor, surface.tapOptions, surface.typingTapTime, inBatch = true, beforeEdit = beforeEdit, rapid = rapidPrefix != null)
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
        if (value.singleOrNull()?.isTemplateAliasCharacter() == true) scheduleAlias(ic)
    }
    if (accepted) { inputMeter.key(value, value == "↵" && enterEditorAction() != null, restoreCorrection); onAccepted() }
    status="Готово"
    if (accepted && surface.hasTypedSymbol && (value == "Пробел" || value == "↵")) {
        surface.page = KeyboardPage.LETTERS
        resize()
    } else if (accepted && pendingTypedSuggestions && value.singleOrNull()?.isLetter() == true) {
        if (letterHeaderChanged) scheduleHeaderRefresh()
    } else refreshBar()
}

private fun KeyboardService.trackCorrection(correction: ru.govorun.input.WordComposition.Correction) {
    lastAutoCorrection = revision to correction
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

private fun KeyboardService.correctTypedWord(value: String, ic: InputConnection, beforeEdit: SurroundingText? = null): ru.govorun.input.WordComposition.Correction? {
    val editor = currentInputEditorInfo ?: return null
    val queryOrAddress = isKeyboardLookup(editor) || KeyboardTextContext.isAddressField(editor.inputType)
    val delimiter = when (value) {
        "Пробел" -> " "
        "↵" -> when (enterEditorAction()) {
            null -> "\n"
            EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE -> if (queryOrAddress) return null else ""
            else -> return null
        }
        ".", ",", "!", "?", ";", ":" -> if (queryOrAddress) return null else value
        else -> return null
    }
    val language = if (surface.russian) "ru" else "en"
    if (value == "Пробел" && beforeEdit != null && !queryOrAddress && !surface.compact &&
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
    if (!typedCorrectionEnabled()) return null
    val personalize = learningAllowed()
    val profanity = Appearance.prefs(this).getBoolean(KeyboardPreferences.PROFANITY, true)
    return backspace.correct(ic, delimiter, correctionLengths(language), beforeEdit, rangeAllowed = { text, start, end ->
        !queryOrAddress || KeyboardTextContext.isQueryWord(text, start, end)
    }) { input ->
        val replacement = if (systemWords(language).protects(input.word)) null
            else typedSuggestions.commitBoundary(language, input, personalize, profanity)
        replacement?.takeUnless { personalize && KeyboardLearning.ignored(this, it) }
    }
}

internal fun KeyboardService.prepareTypedBoundary(ic: InputConnection) {
    if (!typedCorrectionEnabled()) { typedSuggestions.discardBoundary(); return }
    val language = if (surface.russian) "ru" else "en"
    val input = backspace.typedEvidence(ic) ?: run { typedSuggestions.discardBoundary(); return }
    if (systemWords(language).protects(input.word)) { typedSuggestions.discardBoundary(); return }
    if (input.word.length !in correctionLengths(language)) { typedSuggestions.discardBoundary(); return }
    typedSuggestions.prepareBoundary(language, if (language == "ru") input else input.copy(history = emptyList()),
        learningAllowed(),
        Appearance.prefs(this).getBoolean(KeyboardPreferences.PROFANITY, true))
}

private fun KeyboardService.correctionLengths(language: String) = if (language == "ru") 1..64 else 3..24

internal fun KeyboardService.typedCorrectionEnabled(): Boolean {
    if (surface.compact || password || wordEdit.replacement != null) return false
    val editor = currentInputEditorInfo ?: return false
    return KeyboardTextContext.allowsTypedCorrection(editor.inputType) &&
        Appearance.prefs(this).getBoolean(KEY_AUTO_CORRECT, true)
}
