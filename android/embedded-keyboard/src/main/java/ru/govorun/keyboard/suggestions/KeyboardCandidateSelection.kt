// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.view.inputmethod.SurroundingText
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.editor.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.ui.*

internal fun KeyboardService.reviseWordAtCursor(fromToolbar: Boolean = false) {
    if (!visible || surface.compact || gestures.movingCursor) return
    val supported = backspace.supportsWords(currentInputEditorInfo, password)
    // Only a confirmed caret move ends the menu. Let the lookup draw its result
    // directly, without uncovering the candidates from the previous word.
    if (!fromToolbar && headerInitialized && header.commandBar.manuallyOpen) {
        header.commandBar.moveTo(selection = false)
        if (!supported || !KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(this))) refreshBar()
    }
    if (!supported) return
    revision++; main.removeCallbacks(refreshTyped); reviseWord = true; main.post(refreshTyped)
}

internal fun KeyboardService.suggestTypedWord(
    revise: Boolean, wordsRequested: Boolean, recoveredSnapshot: SurroundingText? = null,
    typedAt: Long? = null, tryShortDash: Boolean = true, restoringEditor: Boolean = false,
) {
    val prefs = Appearance.prefs(this)
    if (password || !visible) return
    // A delayed selection callback at the end of our transcript is not a request to edit its last word.
    if ((revise || restoringEditor) && textImprovement.isInitialized() && textImprovement.value.deliveredTarget() != null) return
    val mode = WordSuggestionMode.read(prefs)
    val suggestWords = wordsRequested && mode.show &&
        KeyboardTextContext.allowsWordStrip(currentInputEditorInfo?.inputType ?: 0)
    if (!suggestWords && !backspace.needsRapidConfirmation) return
    val ic = currentInputConnection ?: return
    val lookback = 128
    val lookahead = when {
        revise || restoringEditor -> 128
        suggestWords -> 1
        else -> 0
    }
    val around = recoveredSnapshot ?: EditorCommands.surrounding(ic, lookback, lookahead)
    if (!backspace.settleRapidPrefix(ic, around) && learningAllowed()) historyLearning.discardPending()
    if (!suggestWords) return
    val rawBefore = around?.let {
        val end = minOf(it.selectionStart, it.selectionEnd)
        it.text.subSequence((end - 128).coerceAtLeast(0), end).toString()
    } ?: ic.getTextBeforeCursor(128, 0)?.toString()
    if (rawBefore == null) {
        val target = captureEditor() ?: return
        val rev = revision
        val observedOffer = suggestions.offer
        suggestions.awaitResult(rev)
        suggestions.holdVisibleOffer()
        if (headerInitialized) header.suggestions.interactionsEnabled = false
        fun current() = ownsEditor(target) && revision == rev && suggestions.offer === observedOffer
        // A remote editor can miss the only debounced refresh while it is busy.
        main.postDelayed({
            if (current()) CoroutineScope(Dispatchers.IO).launch {
                val snapshot = try {
                    EditorCommands.surrounding(ic, lookback, lookahead)
                } catch (_: RuntimeException) {
                    null
                }
                main.post {
                    if (!current()) return@post
                    if (snapshot != null) suggestTypedWord(revise, wordsRequested, recoveredSnapshot = snapshot,
                        typedAt = typedAt, tryShortDash = tryShortDash, restoringEditor = restoringEditor)
                    else {
                        suggestions.clearWords()
                        refreshBar()
                    }
                }
            }
        }, 250)
        return
    }
    val selection = around?.let { (it.offset + it.selectionStart) to (it.offset + it.selectionEnd) }
        ?: EditorOps.position(ic)
    if (restoringEditor && (selection == null || selection.first != selection.second)) return
    val editingWord = revise || restoringEditor && around?.let {
        it.text.getOrNull(it.selectionEnd)?.isLetter() == true
    } == true
    val accepted = suggestions.accepted?.takeUnless { editingWord }
    if (accepted != null && (accepted.connection !== ic || selection != (accepted.end to accepted.end) ||
        !rawBefore.endsWith(accepted.word))) { clearSlate(); return }
    // A picked word is complete even while its trailing space is still virtual.
    val before = if (accepted != null) "$rawBefore " else rawBefore
    val language = surface.keyboardLayout.tag
    val lookup = isKeyboardLookup(currentInputEditorInfo)
    val shortcuts = canUseSystemDictionary()
    val shortcut = if (shortcuts && accepted == null && !editingWord && selection != null && selection.first == selection.second)
        systemWords(language).shortcutAtEnd(rawBefore) else null
    val recentDigit = typedDigit?.let {
        it.connection === ic && selection == (it.end to it.end) && rawBefore.endsWith(it.word)
    } == true
    val code = if (shortcut == null && accepted == null && learningAllowed() && (recentDigit || !editingWord && backspace.ownsWord(ic))) {
        PersonalSpellings.codeAtEnd(rawBefore, around?.offset == 0 && rawBefore.length < 128, surface.russian)
            ?.takeIf(::canLearnCandidate)
    } else null
    if (code != null) {
        typedSuggestions.cancel()
        wordEdit.track(code, selection?.first)
        suggestions.offer = SuggestionOffer(words = listOf(code), original = code)
        refreshBar()
        return
    }
    val russian = surface.russian
    val includeShortDash = russian && tryShortDash
    val range = if (editingWord && around != null) ru.govorun.input.AospWordRange.atCursor(
        around.text, around.selectionStart, around.selectionEnd, around.offset, 128,
        keepTrailingHyphen = russian, includeShortDash = includeShortDash) else null
    if (editingWord && range == null) { suggestions.clearWords(); refreshBar(); return }
    val prefix = range?.word ?: shortcut ?: before.takeLastWhile {
        it.isLetter() || it == '\'' || russian && it == '-' || includeShortDash && it == '–'
    }.trimStart('-', '–')
    val suffix = range?.let { it.word.substring(it.cursor - it.start) }.orEmpty()
    if (prefix.isEmpty() && (before.lastOrNull()?.isWhitespace() != true || !mode.nextWord)) {
        suggestions.clearWords(); refreshBar(); return
    }
    val type = currentInputEditorInfo?.inputType ?: 0
    val offerVocabulary = lookup || (KeyboardTextContext.allowsDictionarySuggestions(type) &&
        type and android.text.InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE == 0)
    val analyzed = KeyboardTextContext.analyze(before, prefix.dropLast(suffix.length), type,
        reachesStart = around?.let { it.offset == 0 && minOf(it.selectionStart, it.selectionEnd) <= 128 }
            ?: (before.length < 128))
    val textContext = if (lookup) {
        KeyboardTextContext.Context(emptyList(), opening = false, allowsPersonalContinuations = false, lookup = true)
    } else analyzed
    val session = epoch; val rev = revision
    val personalize = learningAllowed()
    val filter = prefs.getBoolean(KeyboardPreferences.PROFANITY, true)
    val originalBeforeCorrection = if (range == null || around == null || privateMode ||
        !KeyboardTextContext.allowsPersonalLearning(currentInputEditorInfo)) null else
        reviewableCorrections.lastOrNull { it.matches(ic, range.start, prefix, around) }?.original?.takeIf {
            suggestionFilter.visible(it, filter) && !KeyboardLearning.ignored(this, it) &&
                suggestionFilter.visible(prefix, filter) && !KeyboardLearning.ignored(this, prefix)
        }
    val allCharacters = type and android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 &&
        prefs.getBoolean(KeyboardPreferences.CAPITALS, true)
    val capitals = capsLock || allCharacters || (prefix.length > 1 && prefix.all(Char::isUpperCase))
    val saveToAndroid = shortcuts && KeyboardPreferences.saveNewWordsToAndroid(prefs)
    val canAddWord = accepted == null && selection != null && selection.first == selection.second &&
        (personalize || saveToAndroid) && !textContext.lookup && isDictionaryWord(language, prefix) &&
        canLearnCandidate(prefix)
    val enableSpaceCompletion = typedSpaceCompletionEnabled()
    // Only fresh typing may authorize a replacement on Space. Manual choices need no opt-in to replacement.
    val correction = if (!editingWord && !restoringEditor && !textContext.lookup &&
        (enableSpaceCompletion || typedCorrectionEnabled())) {
        backspace.typedEvidence(ic)?.takeIf { it.word == prefix }
            ?.let { if (language == "ru") it else it.copy(history = emptyList()) }
    } else null
    fun deliver(formatted: List<String>, words: List<String>, recommendation: String?,
        unknownWord: Boolean, listedSpelling: Boolean, spaceCompletion: BackspaceEditing.TypedEvidence?) {
        if (session != epoch || rev != revision || !visible || currentInputConnection !== ic) return
        // The post-edit read above already verified this prefix. Avoid a second
        // main-thread round trip for a display-only refresh of the very same
        // keystroke. Revisions, caret moves, restores and corrections still read live.
        val confirmed = typedAt != null && !editingWord && !restoringEditor && accepted == null &&
            recommendation == null && spaceCompletion == null && suffix.isEmpty() && prefix.isNotEmpty() &&
            around != null && selection != null && selection.first == selection.second &&
            selection.second == backspace.ownedCaret(ic) && backspace.confirmedFreshPrefix(ic) == prefix &&
            rawBefore.endsWith(prefix) && around.text.getOrNull(around.selectionEnd)?.isWhitespace() != false
        val current = if (confirmed) around else EditorCommands.surrounding(ic, 128, 1)
        if (current?.let { it.offset + it.selectionStart to it.offset + it.selectionEnd } != selection) return
        if (includeShortDash && '–' in prefix && formatted.isEmpty()) {
            // An unattested compound leaves the dash as a word boundary.
            suggestTypedWord(revise, wordsRequested, recoveredSnapshot = around, typedAt = typedAt,
                tryShortDash = false, restoringEditor = restoringEditor)
            return
        }
        val dictionary = systemWords(language)
        val system = if (!offerVocabulary) emptyList() else {
            val nameCases = TypingCompletionData.readyCases().takeIf { language == "ru" }
            val part = textContext.personalHistory.lastOrNull()?.let { nameCases?.requestedNamePart(it) }
            dictionary.completions(prefix, MAX_KEYBOARD_SUGGESTIONS, includeShortcuts = shortcuts) { word ->
                suggestionFilter.visible(word, filter) && !KeyboardLearning.ignored(this, word) &&
                    (nameCases?.allowsStandalonePatronymic(word, prefix, part) != false ||
                        formatted.any { it.equals(word, ignoreCase = true) })
            }
        }
        val ranked = if (system.isEmpty()) formatted else (system + formatted)
            .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
        val hideTypedLiteral = !listedSpelling && !dictionary.contains(prefix)
        val displayed = when {
            hideTypedLiteral -> ranked.filterNot { it == prefix }
            !textContext.lookup && prefix.singleOrNull()?.isLetter() == true ->
                ranked.filterNot { it.equals(prefix, ignoreCase = true) }
            else -> ranked
        }
        val original = prefix.takeIf {
            personalize && learningAllowed() && it.length >= 2 &&
                backspace.supportsWords(currentInputEditorInfo, privateMode) &&
                PersonalDictionary.memory(this, language).accepts(it) &&
                (!KeyboardLearning.ignored(this, it) || suffix.isEmpty() && backspace.ownsWord(ic)) &&
                suggestionFilter.visible(it, filter)
        }
        wordEdit.track(prefix, selection?.takeIf { it.first == it.second }?.first, suffix)
        // The review action restores the input. It is not a new spelling recommendation.
        val offered = if (originalBeforeCorrection == null) displayed else
            (listOf(originalBeforeCorrection, prefix) + displayed)
                .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
        val typedPrefix = selection?.takeIf {
            it.first == it.second && language == "ru" && !lookup && accepted == null && system.isEmpty() &&
                suffix.isEmpty() && (prefix.isNotEmpty() || textContext.predictionHistory.isNotEmpty()) &&
                originalBeforeCorrection == null
        }?.let { TypedCandidatePrefix(prefix, it.first - prefix.length) }
        val previous = suggestions.offer
        val continued = previous.typedPrefix
        val narrowing = typedPrefix != null && continued != null && typedPrefix.start == continued.start &&
            prefix.length > continued.text.length && prefix.startsWith(continued.text)
        // Keep the first matching candidate until it has been fully entered.
        val retained = if (narrowing && recommendation == null) previous.words.take(3).firstOrNull {
            it.startsWith(prefix, ignoreCase = true) &&
                it.all { char -> char.isLetter() || char == '-' } &&
                suggestionFilter.visible(it, filter) && !KeyboardLearning.ignored(this, it)
        }?.takeIf { it.length > prefix.length } else null
        val rankedCandidates = if (retained == null || offered.firstOrNull() == retained) offered else
            (listOf(retained) + offered.filterNot { it.equals(retained, ignoreCase = true) }).take(MAX_KEYBOARD_SUGGESTIONS)
        val atWord = editingWord || current?.let { it.text.getOrNull(it.selectionEnd)?.isLetter() != true } == true
        val saveableSpelling = unknownWord && canAddWord && !dictionary.protects(prefix)
        val typedLiteral = prefix.takeIf {
            it.length >= 2 && atWord && !textContext.lookup && originalBeforeCorrection == null &&
                (saveableSpelling || !hideTypedLiteral && (original != null || it in rankedCandidates))
        }
        val visible = if (typedLiteral == null) rankedCandidates else
            (listOf(typedLiteral) + rankedCandidates.filterNot { it == typedLiteral }).take(MAX_KEYBOARD_SUGGESTIONS)
        val continuation = textContext.personalHistory.takeIf {
            it.isNotEmpty() && textContext.allowsPersonalContinuations && personalize && learningAllowed()
        }?.let { ContinuationChoice(it, PersonalDictionary.profile(this).continuations.generation()) }
        val visibleCorrection = recommendation?.takeIf {
            current != null && !editingWord && !restoringEditor && accepted == null && suffix.isEmpty() && it != prefix &&
                it in visible.take(3) && it !in system && !dictionary.protects(prefix)
        }
        if (current != null && visibleCorrection != null) {
            backspace.offerWord(ic, prefix, current)
        }
        suggestions.offer = SuggestionOffer(
            words = visible.prioritizeVisibleCorrection(typedLiteral, visibleCorrection),
            original = typedLiteral ?: original,
            // A literal keeps its own slot even if it was the previous completion.
            // The same text at the same caret must not depend on the previous row.
            typedLiteral = typedLiteral,
            undoSpelling = originalBeforeCorrection,
            unlistedOriginal = typedLiteral != null && saveableSpelling,
            recommendation = visibleCorrection,
            boundaryInput = correction,
            spaceCompletion = spaceCompletion.takeIf { visibleCorrection != null },
            typedPrefix = typedPrefix,
            learningWords = if (personalize) formatted.zip(words).toMap() else emptyMap(),
            continuation = continuation,
            systemWords = system.filterTo(mutableSetOf()) { it in visible },
        )
        refreshTypedCandidateRow()
    }
    val nextWordText = rawBefore.takeIf {
        language == "ru" && !editingWord && !lookup && accepted == null && suffix.isEmpty() &&
            prefix.isNotEmpty() && prefix.all(Char::isLetter) && backspace.typedBoundaryPrefix(ic) == prefix &&
            mode.nextWord
    }
    val taps = if (!privateMode && !editingWord && !restoringEditor) backspace.tapEvidence(ic, prefix) else emptyList()
    val literalAtCaret = !textContext.lookup && originalBeforeCorrection == null &&
        (editingWord || around?.let { it.text.getOrNull(it.selectionEnd)?.isLetter() != true } == true)
    suggestions.awaitResult(rev)
    typedSuggestions.request(language, prefix, textContext, type, personalize, filter, capitals, taps, correction,
        enableSpaceCompletion = enableSpaceCompletion, checkDictionaryWord = canAddWord && !restoringEditor &&
            (editingWord || backspace.lastLetterTap != null && backspace.ownsWord(ic)),
        readLearnedWords = offerVocabulary && canReadLearnedWords(), nextWordText = nextWordText, typedAt = typedAt,
        literalAtCaret = literalAtCaret, restoringEditor = restoringEditor || revise,
        manualAtCaret = literalAtCaret && accepted == null && supportsTypedCorrections(),
        deliver = ::deliver)
}

internal fun KeyboardService.commitCandidate(word: String) {
    if (suggestions.holdingVisibleOffer) return
    val ic = currentInputConnection ?: return
    val offer = suggestions.offer
    val previous = wordEdit.word ?: return
    val language = surface.keyboardLayout.tag
    val selectedFromSystem = word in offer.systemWords
    if (selectedFromSystem) {
        val dictionary = systemWords(language)
        val current = if (wordEdit.undo != null) dictionary.contains(offer.learningWords[word] ?: word)
            else dictionary.offers(previous, word)
        if (!current) { clearSlate(); return }
    }
    val caret = wordEdit.end ?: return
    val left = previous.dropLast(wordEdit.suffix.length)
    val anchor = suggestions.accepted?.takeIf { previous.isEmpty() }
    val live = EditorCommands.surrounding(ic, maxOf(128, left.length), wordEdit.suffix.length + 1)
    val snapshot = live ?: if (anchor == null && wordEdit.suffix.isEmpty())
        backspace.offeredSnapshot(ic, previous, caret) else null
    val at = snapshot?.selectionEnd ?: -1
    val choosingTypedSpelling = word == offer.original && word == previous &&
        wordEdit.suffix.isEmpty() && learningAllowed() && (backspace.ownsWord(ic) ||
            typedDigit?.let { it.connection === ic && it.end == caret && word.endsWith(it.word) } == true)
    if (snapshot == null || snapshot.selectionStart != at || snapshot.offset + at != caret ||
        at < left.length || !snapshot.text.subSequence(0, at).endsWith(left) ||
        !snapshot.text.subSequence(at, snapshot.text.length).startsWith(wordEdit.suffix) ||
        (anchor != null && (anchor.connection !== ic || anchor.end != caret || !snapshot.text.subSequence(0, at).endsWith(anchor.word))) ||
        (word !in offer.words && word !in offer.swipeAlternatives && word != offer.alternateSpelling) ||
        (KeyboardLearning.ignored(this, word) && !choosingTypedSpelling)) {
        clearSlate()
        return
    }
    if (!backspace.release(ic)) return
    val correction = wordEdit.replacement?.takeIf { it.text == previous && validReplacement(it, ic) }
    val baseline = correction?.baseline ?: wordEdit.baseline
    val reviewed = reviewableCorrections.lastOrNull {
        it.original == word && it.matches(ic, caret - left.length, previous, snapshot)
    }
    val saveToAndroid = offer.unlistedOriginal && word == offer.original && savesNewWordsToAndroid()
    val explicit = (word == offer.original || reviewed != null) && learningAllowed()
    val learned = when {
        choosingTypedSpelling -> word
        word == previous && correction != null -> correction.learnedText
        else -> offer.learningWords[word] ?: word
    }
    val continuation = offer.continuation
    val inserted = if (anchor == null) word else " $word"
    val start = at - left.length
    val context = when {
        live == null || !learningAllowed() || snapshot.text.getOrNull(at + wordEdit.suffix.length)?.isWhitespace() == false -> null
        anchor != null -> KeyboardTextContext.personalHistory(snapshot.text.subSequence(0, at).toString() + " ", snapshot.offset == 0)
        start == 0 && snapshot.offset != 0 || snapshot.text.getOrNull(start - 1)?.isWhitespace() == false -> null
        else -> KeyboardTextContext.personalHistory(snapshot.text.subSequence(0, start), snapshot.offset == 0)
    }
    if (word == previous && wordEdit.suffix.isNotEmpty()) {
        quickPaste.inputCommitted()
        if (saveToAndroid) saveSystemDictionaryWord(language, word)
        else if (explicit) rememberWord(language, learned, baseline, explicit = true, continuation = continuation, safeContext = context)
        clearSlate()
        return
    }
    val end = caret - left.length + inserted.length
    revision++
    spaceTap = null
    clearEditorAction()
    if (inserted != previous) {
        beforeHistoryEdit(ic, letters = true)
        if (!wordEdit.replaceTrackedWord(ic, inserted)) { clearSlate(); return }
        if (reviewed != null) {
            reviewableCorrections.remove(reviewed)
            rememberRevertedCorrection(reviewed.original, reviewed.corrected)
        }
        continueTypingEdit(inserted.codePointCount(0, inserted.length) - previous.codePointCount(0, previous.length), end)
    }
    quickPaste.inputCommitted()
    inputMeter.suggestion(previous, word, wordEdit.undo != null || correction != null, anchor != null)
    if (saveToAndroid) saveSystemDictionaryWord(language, word)
    else if (!selectedFromSystem && (explicit || word != previous || correction != null))
        rememberWord(language, learned, baseline, explicit = explicit, continuation = continuation, safeContext = context)
    if (!saveToAndroid && choosingTypedSpelling && context != null && PersonalSpellings.accepts(word, surface.russian))
        rememberExactSpelling(language, word)
    val continueAfterChoice = !isKeyboardLookup(currentInputEditorInfo) &&
        KeyboardTextContext.allowsPersonalContinuations(currentInputEditorInfo?.inputType ?: 0)
    val prefs = Appearance.prefs(this)
    val showContinuations = continueAfterChoice && WordSuggestionMode.read(prefs).nextWord
    clearSlate(redraw = false)
    wordEdit.committed(word, end, undo = null)
    if (showContinuations) suggestions.holdVisibleOffer(offer)
    scheduleAlias(ic)
    refreshBar()
    if (continueAfterChoice) {
        val accepted = AcceptedCandidate(ic, end, word)
        suggestions.accepted = accepted
        main.post {
            if (suggestions.accepted === accepted && currentInputConnection === ic)
                suggestTypedWord(revise = false, wordsRequested = true)
        }
    }
}
