// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.dictation.confirmKeptDictation
import ru.govorun.keyboard.editor.learningAllowed
import ru.govorun.keyboard.editor.resetCorrectionHistory
import ru.govorun.keyboard.*
import ru.govorun.keyboard.KeyboardService.TypedWordObservation
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.refreshBar

internal fun KeyboardService.flushContinuations(editorFinished: Boolean = false) {
    val continuations = PersonalDictionary.profile(this).continuations
    val generation = continuations.generation()
    learningWorker.execute {
        try { continuations.flush(generation, editorFinished) }
        catch (_: java.io.IOException) { android.util.Log.w("GovorunDictionary", "Personal history could not be saved") }
    }
}

internal fun KeyboardService.personalContext(ic: InputConnection, word: String, beforeEdit: SurroundingText? = null): List<String>? {
    if (!learningAllowed() || word.isEmpty() || (!word.all(Char::isLetter) && !KeyboardTextContext.isSingleDigit(word) &&
        !PersonalSpellings.numberedLabel(word, surface.russian))) return null
    val around = beforeEdit ?: ru.govorun.input.EditorCommands.surrounding(ic, 128, 1) ?: return null
    val end = around.selectionEnd
    val start = end - word.length
    if (around.selectionStart != end || start < 0 || (start == 0 && around.offset != 0) ||
        around.text.getOrNull(start - 1)?.isWhitespace() == false ||
        around.text.getOrNull(end)?.isWhitespace() == false ||
        !around.text.subSequence(start, end).toString().equals(word, ignoreCase = true)) return null
    return KeyboardTextContext.personalHistory(around.text.subSequence(0, start), around.offset == 0)
}

internal fun KeyboardService.observeTypedWord(ic: InputConnection, beforeEdit: SurroundingText?, allowNumberedLabel: Boolean): TypedWordObservation? {
    if (!learningAllowed()) return null
    val typed = backspace.typedEvidence(ic)?.word ?: typedDigit?.takeIf {
        it.connection === ic && EditorOps.position(ic) == (it.end to it.end)
    }?.word ?: return null
    if (!canLearnCandidate(typed)) return null
    val around = beforeEdit ?: ru.govorun.input.EditorCommands.surrounding(ic, 128, 1) ?: return null
    if (around.offset < 0) return null
    val word = if (allowNumberedLabel && KeyboardTextContext.isSingleDigit(typed)) {
        val before = around.text.subSequence(0, around.selectionEnd)
        if (!before.endsWith(typed)) return null
        PersonalSpellings.codeAtEnd(before, around.offset == 0, surface.russian)
            ?.takeIf { PersonalSpellings.numberedLabel(it, surface.russian) && canLearnCandidate(it) } ?: typed
    } else typed
    val history = personalContext(ic, word, around) ?: return null
    return TypedWordObservation(ic, around.offset + around.selectionEnd, if (surface.russian) "ru" else "en", word, history)
}

internal fun KeyboardService.finishTypedWord() {
    inputMeter.finish()
    confirmKeptDictation(currentInputConnection)
    if (learningAllowed()) flushContinuations(editorFinished = true)
}

internal fun KeyboardService.finishSentLearning(connection: InputConnection) {
    historyLearning.finishTyped(connection)
    flushContinuations(editorFinished = true)
}

internal fun KeyboardService.rememberTypedWord(observation: TypedWordObservation) {
    val (connection, end, language, word, history) = observation
    val profile = PersonalDictionary.profile(this)
    val expected = profile.feedback.generation()
    val choice = ContinuationChoice(history, profile.continuations.generation())
    historyLearning.rememberTyped(connection, end, language, word) {
        if (profile.feedback.generation() != expected || !Appearance.prefs(this).getBoolean("learn_words", true))
            return@rememberTyped
        val wasHidden = KeyboardLearning.ignored(this, word)
        if (language == "ru" && word.length >= 4 && Appearance.prefs(this).getBoolean(KEY_AUTO_CORRECT, true) &&
            (!profile.words(language).contains(word) || profile.feedback.learnedFromTyping(language, word)) &&
            typedSuggestions.boundaryCorrection.hasExactMissingSpace(word, history)) return@rememberTyped
        if (wasHidden) PersonalDictionary.restoreSuggestion(this, word, { it() })
        if (!learningStillAllowed(word)) return@rememberTyped
        try {
            val label = PersonalSpellings.numberedLabel(word, language == "ru")
            val vocabulary = profile.vocabulary(language)
            val memory = if (label) profile.spellings(language) else vocabulary.words
            val generation = memory.resetGeneration()
            val alreadyLearned = memory.contains(word)
            val implicit = !alreadyLearned || profile.feedback.learnedFromTyping(language, word)
            val spelling = if (language == "ru" && implicit && !label) word.lowercase(java.util.Locale.ROOT) else word
            // Restoring a hidden suggestion already records this occurrence in the word dictionary.
            val recordedByRestore = wasHidden && !label && alreadyLearned
            val eligible = word.length >= 2 && memory.accepts(spelling) && memory.available() &&
                (!implicit || label || vocabulary.allowsImplicitTyping(word))
            val confirmed = !recordedByRestore && eligible &&
                (alreadyLearned || profile.feedback.confirm(language, word, expected))
            val saved = recordedByRestore || confirmed && memory.learnIfUnchanged(spelling, generation)
            if (saved) typedSuggestions.boundaryCorrection.discardBoundary()
            val recent = language == "ru" && eligible && word.length >= PersonalTypedWords.RECENT_WORD_LENGTH
            if (saved || recent) {
                main.post {
                    val prefix = wordEdit.word
                    if (visible && learningAllowed() && prefix != null && prefix.length >= 2 &&
                        word.startsWith(prefix, ignoreCase = true)) suggestTypedWord(revise = false, wordsRequested = true)
                }
            }
        } catch (_: java.io.IOException) {
            android.util.Log.w("GovorunDictionary", "Typed word confirmation could not be saved")
        }
        if (choice.history.isNotEmpty()) savePersonalContinuation(language, choice, word, retyped = true)
    }
}

internal fun KeyboardService.discardCorrectedJoin(language: String, original: String) {
    if (!learningAllowed()) return
    historyLearning.cancel(language, original)
    historyLearning.cancelTypedWord(language, original)
    val profile = PersonalDictionary.profile(this)
    val generation = profile.feedback.generation()
    learningWorker.execute {
        if (profile.feedback.generation() != generation || !learningStillAllowed(original)) return@execute
        try {
            if (profile.feedback.learnedFromTyping(language, original) && profile.words(language).contains(original)) {
                profile.forget(language, original)
            } else profile.feedback.discardTypingConfirmation(language, original, generation)
        } catch (_: java.io.IOException) {
            android.util.Log.w("GovorunDictionary", "Corrected boundary history could not be removed")
        }
    }
}

internal fun KeyboardService.rememberRevertedCorrection(original: String, replacement: String) {
    if (!learningAllowed() || KeyboardLearning.ignored(this, original)) return
    val language = if (surface.russian) "ru" else "en"
    historyLearning.cancel(language, replacement)
    val vocabulary = PersonalDictionary.profile(this).vocabulary(language)
    val memory = vocabulary.words
    if (!memory.accepts(original)) return
    val evidence = PersonalDictionary.profile(this).feedback
    val expected = evidence.generation()
    val generation = memory.resetGeneration()
    learningWorker.execute {
        try {
            if (!learningStillAllowed(original) || memory.resetGeneration() != generation || !memory.available()) return@execute
            val known = vocabulary.general(original)
            if (!known && original.length !in 2..4) return@execute
            val confirmed = evidence.reject(language, original, replacement, expected)
            if (confirmed && known) memory.learnIfUnchanged(original, generation)
            typedSuggestions.boundaryCorrection.discardBoundary()
        } catch (_: java.io.IOException) {
            android.util.Log.w("GovorunDictionary", "Correction feedback could not be saved")
        }
    }
}

internal fun KeyboardService.canLearnCandidate(word: String) = suggestionFilter.visible(word,
    Appearance.prefs(this).getBoolean(KeyboardPreferences.PROFANITY, true))

private fun KeyboardService.learningStillAllowed(word: String) =
    Appearance.prefs(this).getBoolean("learn_words", true) &&
        !KeyboardLearning.ignored(this, word) && canLearnCandidate(word)

internal fun KeyboardService.savePersonalContinuation(language: String, choice: ContinuationChoice, word: String,
    scheduleFlush: Boolean = true, retyped: Boolean = false) {
    if (!learningStillAllowed(word)) return
    val profile = PersonalDictionary.profile(this)
    val vocabulary = profile.vocabulary(language)
    if (!vocabulary.recognizes(word)) return
    val history = vocabulary.context(choice.history) { !KeyboardLearning.ignored(this, it) && canLearnCandidate(it) }
    if (history.words.isEmpty()) return
    try {
        profile.continuations.remember(history.words, word, choice.generation, history.privateWords, retyped)
        if (scheduleFlush) schedulePersonalFlush(choice.generation, history.words.last())
    } catch (_: java.io.IOException) {
        android.util.Log.w("GovorunDictionary", "Personal continuation could not be saved")
    }
}

internal fun KeyboardService.schedulePersonalFlush(generation: Long, learnedAfter: String? = null) {
    main.post {
        if (learningWorker.isShutdown || PersonalDictionary.profile(this).continuations.generation() != generation) return@post
        main.removeCallbacks(flushPersonalContinuations)
        main.postDelayed(flushPersonalContinuations, PersonalContinuations.RECENT_MILLIS)
        if (learnedAfter != null && visible && learningAllowed() && typedSuggestions.expectsContinuationAfter(learnedAfter))
            suggestTypedWord(revise = false, wordsRequested = true)
    }
}

internal fun KeyboardService.discardRecentLearning() {
    resetCorrectionHistory()
    dictationEditor.forgetLearning()
    main.removeCallbacks(flushPersonalContinuations)
    historyLearning.discardPending()
    PersonalDictionary.profile(this).feedback.invalidatePendingLearning()
    val continuations = PersonalDictionary.profile(this).continuations
    continuations.invalidatePendingLearning()
    learningWorker.execute { continuations.discardInvalidated() }
}

internal fun KeyboardService.rememberWord(language: String, word: String, previous: String? = null, explicit: Boolean = false,
    continuation: ContinuationChoice? = null,
    safeContext: List<String>? = currentInputConnection?.let { personalContext(it, word) },
    onSaved: ((Boolean) -> Unit)? = null) {
    if (!learningAllowed() || safeContext == null || !canLearnCandidate(word)) {
        onSaved?.invoke(false)
        return
    }
    if (explicit && KeyboardLearning.ignored(this, word)) {
        PersonalDictionary.restoreSuggestion(this, word, { learningWorker.execute(it) }) { restored ->
            typedSuggestions.boundaryCorrection.discardBoundary()
            if (onSaved != null) main.post { onSaved(restored) }
        }
        return
    }
    val vocabulary = PersonalDictionary.profile(this).vocabulary(language)
    val memory = vocabulary.words
    if (onSaved != null && !memory.accepts(word)) {
        onSaved(false)
        return
    }
    val evidence = PersonalDictionary.profile(this).feedback
    val evidenceGeneration = evidence.generation()
    if (KeyboardTextContext.isSingleDigit(word)) {
        if (continuation != null) learningWorker.execute {
            savePersonalContinuation(language, continuation.copy(history = safeContext), word)
        }
        return
    }
    val session = epoch
    historyLearning.remember(language, word, previous, memory, explicit) { generation ->
        var saved = false
        try {
            val known = vocabulary.recognizes(word)
            if (learningStillAllowed(word) && (explicit || known) && evidence.generation() == evidenceGeneration) {
                val safePrevious = previous?.takeIf(vocabulary::recognizes)
                saved = memory.learnIfUnchanged(word, safePrevious, generation)
                if (saved) {
                    if (explicit) evidence.discardTypingConfirmation(language, word, evidenceGeneration)
                    typedSuggestions.boundaryCorrection.discardBoundary()
                }
                if (continuation != null) savePersonalContinuation(language, continuation.copy(history = safeContext), word, retyped = explicit)
            }
        } catch (_: java.io.IOException) {
            if (onSaved == null) main.post { if (epoch == session) { status = "Не удалось запомнить исправление"; refreshBar() } }
        }
        if (onSaved != null) main.post { onSaved(saved) }
    }
}

internal fun KeyboardService.beforeHistoryEdit(connection: android.view.inputmethod.InputConnection, deletion: Boolean = false,
    letters: Boolean = false, beforeEdit: SurroundingText? = null, rapidPrefix: String? = null): SurroundingText? {
    if (deletion || letters) RecoveryText.clear()
    return if (learningAllowed()) historyLearning.beforeEdit(connection, if (surface.russian) "ru" else "en", deletion, letters, backspace, beforeEdit, rapidPrefix) else null
}

internal fun KeyboardService.rememberExactSpelling(language: String, word: String) {
    val profile = PersonalDictionary.profile(this)
    val generation = profile.feedback.generation()
    val session = epoch
    learningWorker.execute {
        if (profile.feedback.generation() != generation ||
            !Appearance.prefs(this).getBoolean("learn_words", true) || !canLearnCandidate(word)) return@execute
        try {
            val memory = profile.spellings(language)
            synchronized(memory) {
                if (profile.feedback.generation() == generation) memory.learn(word)
            }
        } catch (_: java.io.IOException) {
            main.post { if (epoch == session) { status = "Не удалось запомнить написание"; refreshBar() } }
        }
    }
}

private fun KeyboardService.hideContinuation(word: String, choice: ContinuationChoice, language: String) {
    val session = epoch
    historyLearning.cancelTypedWord(language, word)
    learningWorker.execute {
        val profile = PersonalDictionary.profile(this)
        val history = profile.vocabulary(language).context(choice.history) { canLearnCandidate(it) && !KeyboardLearning.ignored(this, it) }
        if (history.words.isEmpty()) {
            main.post { if (epoch == session && visible) forgetWord(word, language) }
            return@execute
        }
        val saved = try {
            profile.continuations.hideAfter(history.words, history.privateWords, word, choice.generation)
        } catch (_: java.io.IOException) { false }
        main.post {
            if (epoch != session || !visible) return@post
            if (!saved) status = "Не удалось убрать подсказку"
            suggestTypedWord(revise = false, wordsRequested = true)
            if (!saved) refreshBar()
        }
    }
    typedSuggestions.cancel()
    suggestions.hideContinuation(word)
    refreshBar()
}

internal fun KeyboardService.forgetSuggestion(word: String) {
    val language = if (surface.russian) "ru" else "en"
    val choice = suggestions.offer.continuation
    if (wordEdit.word == "" && choice != null && learningAllowed()) {
        hideContinuation(word, choice, language)
    } else forgetWord(word, language)
}

private fun KeyboardService.forgetWord(word: String, language: String) {
    historyLearning.cancel(language, word)
    KeyboardLearning.setHidden(this, word, hidden = true)
    backspace.discardLearningPrefix(word)
    if (typedDigit?.word == word) typedDigit = null
    confirmKeptDictation(currentInputConnection)
    historyLearning.cancelTypedWord(language, word)
    learningWorker.execute {
        try {
            PersonalDictionary.profile(this).forget(language, word)
            typedSuggestions.boundaryCorrection.discardBoundary()
        } catch (_: java.io.IOException) {
            main.post { status = "Не удалось удалить слово из личных подсказок"; refreshBar() }
        }
    }
    typedSuggestions.cancel()
    typedSuggestions.boundaryCorrection.discardBoundary()
    suggestions.forget(word)
    refreshBar()
}
