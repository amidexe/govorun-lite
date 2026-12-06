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

internal fun KeyboardService.reviseWordAtCursor() {
    if (!visible || surface.compact || gestures.movingCursor || !backspace.supportsWords(currentInputEditorInfo, password)) return
    revision++; main.removeCallbacks(refreshTyped); reviseWord = true; main.post(refreshTyped)
}

internal fun KeyboardService.suggestTypedWord(
    revise: Boolean, wordsRequested: Boolean, recoveredSnapshot: SurroundingText? = null,
) {
    val prefs = Appearance.prefs(this)
    if (password || !visible) return
    val suggestWords = wordsRequested && prefs.getBoolean(KeyboardPreferences.TYPED_SUGGESTIONS, true) &&
        prefs.getBoolean(KeyboardPreferences.SUGGESTIONS, true)
    // Reuse the debounced word snapshot for the quick correction affordance.
    val checkParagraph = wantsTypingEditSnapshot()
    if (!suggestWords && !checkParagraph && !backspace.needsRapidConfirmation) return
    val ic = currentInputConnection ?: return
    val paragraphWindow = MAX_KEYBOARD_PARAGRAPH_EDIT * 2 + 1
    val lookback = if (checkParagraph) paragraphWindow else 128
    val lookahead = if (checkParagraph) paragraphWindow else if (revise) 128 else 0
    val around = recoveredSnapshot ?: EditorCommands.surrounding(ic, lookback, lookahead)
    if (!backspace.settleRapidPrefix(ic, around) && learningAllowed()) historyLearning.discardPending()
    if (checkParagraph) observeTypedParagraph(around)
    if (!suggestWords) return
    val rawBefore = around?.let {
        val end = minOf(it.selectionStart, it.selectionEnd)
        it.text.subSequence((end - 128).coerceAtLeast(0), end).toString()
    } ?: ic.getTextBeforeCursor(128, 0)?.toString()
    if (rawBefore == null) {
        suggestions.clearWords()
        refreshBar()
        val target = captureEditor() ?: return
        val rev = revision
        fun current() = ownsEditor(target) && revision == rev
        // A remote editor can miss the only debounced refresh while it is busy.
        main.postDelayed({
            if (current()) CoroutineScope(Dispatchers.IO).launch {
                val snapshot = try {
                    EditorCommands.surrounding(ic, lookback, lookahead)
                } catch (_: RuntimeException) {
                    null
                }
                if (snapshot != null) main.post {
                    if (current()) suggestTypedWord(revise, wordsRequested, recoveredSnapshot = snapshot)
                }
            }
        }, 250)
        return
    }
    val selection = around?.let { (it.offset + it.selectionStart) to (it.offset + it.selectionEnd) }
        ?: EditorOps.position(ic)
    val accepted = suggestions.accepted?.takeUnless { revise }
    if (accepted != null && (accepted.connection !== ic || selection != (accepted.end to accepted.end) ||
        !rawBefore.endsWith(accepted.word))) { clearSlate(); return }
    // A picked word is complete even while its trailing space is still virtual.
    val before = if (accepted != null) "$rawBefore " else rawBefore
    val language = if (surface.russian) "ru" else "en"
    val lookup = isKeyboardLookup(currentInputEditorInfo)
    val shortcuts = canUseSystemDictionary()
    val shortcut = if (shortcuts && accepted == null && !revise && selection != null && selection.first == selection.second)
        systemWords(language).shortcutAtEnd(rawBefore) else null
    val recentDigit = typedDigit?.let {
        it.connection === ic && selection == (it.end to it.end) && rawBefore.endsWith(it.word)
    } == true
    val code = if (shortcut == null && accepted == null && learningAllowed() && (recentDigit || !revise && backspace.ownsWord(ic))) {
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
    val range = if (revise && around != null) ru.govorun.input.AospWordRange.atCursor(
        around.text, around.selectionStart, around.selectionEnd, around.offset, 128) else null
    if (revise && range == null) { suggestions.clearWords(); refreshBar(); return }
    val prefix = range?.word ?: shortcut ?: before.takeLastWhile {
        it.isLetter() || it == '\'' || surface.russian && it == '-'
    }.trimStart('-')
    val suffix = range?.let { it.word.substring(it.cursor - it.start) }.orEmpty()
    if (prefix.isEmpty() && before.lastOrNull()?.isWhitespace() != true) {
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
            suggestionFilter.visible(it, filter) && !KeyboardLearning.ignored(this, it)
        }
    val allCharacters = type and android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 &&
        prefs.getBoolean(KeyboardPreferences.CAPITALS, true)
    val capitals = capsLock || allCharacters || (prefix.length > 1 && prefix.all(Char::isUpperCase))
    val canAddWord = accepted == null && selection != null && selection.first == selection.second &&
        canUseSystemDictionary() && !textContext.lookup && isDictionaryWord(language, prefix)
    fun deliver(formatted: List<String>, words: List<String>, recommendation: String?, completionFirst: Boolean,
        unknownWord: Boolean) {
        if (session != epoch || rev != revision || !visible || currentInputConnection !== ic) return
        val current = EditorCommands.surrounding(ic, 128, 1)
        if (current?.let { it.offset + it.selectionStart to it.offset + it.selectionEnd } != selection) return
        val dictionary = systemWords(language)
        val system = if (!offerVocabulary) emptyList() else dictionary.completions(prefix, MAX_KEYBOARD_SUGGESTIONS, includeShortcuts = shortcuts) {
            suggestionFilter.visible(it, filter) && !KeyboardLearning.ignored(this, it)
        }
        val displayed = if (system.isEmpty()) formatted else (system + formatted)
            .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
        val original = prefix.takeIf {
            personalize && learningAllowed() && it.length >= 2 &&
                backspace.supportsWords(currentInputEditorInfo, privateMode) &&
                PersonalDictionary.memory(this, language).accepts(it) &&
                (!KeyboardLearning.ignored(this, it) || suffix.isEmpty() && backspace.ownsWord(ic)) &&
                suggestionFilter.visible(it, filter)
        }
        wordEdit.track(prefix, selection?.takeIf { it.first == it.second }?.first, suffix)
        val withOriginal = original?.let {
            // Retain the user's exact spelling and the order of contextual alternatives.
            if (original in displayed) displayed
            else displayed.toMutableList().apply {
                add(if ((completionFirst || system.isNotEmpty()) && isNotEmpty()) 1 else 0, original)
            }.take(MAX_KEYBOARD_SUGGESTIONS)
        } ?: displayed
        val visible = if (originalBeforeCorrection == null) withOriginal else
            (listOf(originalBeforeCorrection) + withOriginal.filterNot { it == originalBeforeCorrection }).take(MAX_KEYBOARD_SUGGESTIONS)
        val continuation = textContext.personalHistory.takeIf {
            it.isNotEmpty() && textContext.allowsPersonalContinuations && personalize && learningAllowed()
        }?.let { ContinuationChoice(it, PersonalDictionary.profile(this).continuations.generation()) }
        val visibleCorrection = recommendation?.takeIf { it in visible && it !in system && !dictionary.protects(prefix) }
        if (current != null && !revise && accepted == null && suffix.isEmpty() &&
            visibleCorrection != null && visibleCorrection != prefix) {
            backspace.offerWord(ic, prefix, current)
        }
        suggestions.offer = SuggestionOffer(
            words = visible,
            original = original,
            recommendation = visibleCorrection,
            learningWords = if (personalize) formatted.zip(words).toMap() else emptyMap(),
            continuation = continuation,
            systemWords = system.filterTo(mutableSetOf()) { it in visible },
            dictionaryWord = if (canAddWord && canUseSystemDictionary() && !dictionary.protects(prefix) &&
                (unknownWord || prefix in visible && prefix == original)) {
                val caret = checkNotNull(selection).first
                DictionaryWord(prefix, language, caret - (prefix.length - suffix.length), caret + suffix.length,
                    rev, showDirectly = unknownWord)
            } else null,
        )
        refreshBar()
    }
    val taps = if (!privateMode && !revise) backspace.tapEvidence(ic, prefix) else emptyList()
    val correction = if (!revise && !textContext.lookup && typedCorrectionEnabled()) {
        backspace.typedEvidence(ic)?.takeIf { it.word == prefix }
            ?.let { if (language == "ru") it else it.copy(history = emptyList()) }
    } else null
    typedSuggestions.request(language, prefix, textContext, type, personalize, filter, capitals, taps, correction,
        checkDictionaryWord = canAddWord && revise, readLearnedWords = offerVocabulary && canReadLearnedWords(), deliver = ::deliver)
}

internal fun KeyboardService.commitCandidate(word: String) {
    val ic = currentInputConnection ?: return
    val offer = suggestions.offer
    val previous = wordEdit.word ?: return
    val language = if (surface.russian) "ru" else "en"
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
        if (explicit) rememberWord(language, learned, baseline, explicit = true, continuation = continuation, safeContext = context)
        clearSlate()
        return
    }
    val end = caret - left.length + inserted.length
    val undo = wordEdit.undo?.takeIf { anchor == null }?.let { it.copy(text = it.text.dropLast(previous.length) + word, end = end) }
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
    inputMeter.suggestion(previous, word, wordEdit.undo != null || correction != null, anchor != null)
    if (!selectedFromSystem && (explicit || word != previous || correction != null))
        rememberWord(language, learned, baseline, explicit = explicit, continuation = continuation, safeContext = context)
    if (choosingTypedSpelling && context != null && PersonalSpellings.accepts(word, surface.russian))
        rememberExactSpelling(language, word)
    clearSlate(redraw = false)
    wordEdit.committed(word, end, undo)
    scheduleAlias(ic)
    refreshBar()
    if (!isKeyboardLookup(currentInputEditorInfo) &&
        KeyboardTextContext.allowsPersonalContinuations(currentInputEditorInfo?.inputType ?: 0)) {
        val accepted = AcceptedCandidate(ic, end, word)
        suggestions.accepted = accepted
        main.post {
            if (suggestions.accepted === accepted && currentInputConnection === ic)
                suggestTypedWord(revise = false, wordsRequested = true)
        }
    }
}
