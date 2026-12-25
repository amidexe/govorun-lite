// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.suggestions.KeyboardLearning
import ru.govorun.keyboard.suggestions.SuggestionOffer
import ru.govorun.keyboard.suggestions.canUseSystemDictionary
import ru.govorun.keyboard.suggestions.systemWords
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.MAX_KEYBOARD_SUGGESTIONS
import ru.govorun.keyboard.ui.continueTypingEdit
import ru.govorun.keyboard.ui.refreshBar
import ru.govorun.keyboard.ui.resetTools
import ru.govorun.swipecore.GestureInput

internal data class SwipeRequest(
    val points: List<TracePoint>,
    val bounds: Map<Char, FloatArray>,
    val language: String,
    val pasteOffer: Long?,
)

internal fun KeyboardService.recognize(points: List<TracePoint>) {
    if (password || !visible || points.size < 2) return
    header.resetTools()
    shiftTime = 0L
    spaceTap = null
    inputMeter.trace(points, surface.width, surface.statisticsLetterHeight(), resources.displayMetrics.xdpi, resources.displayMetrics.ydpi)
    val request = SwipeRequest(points.toList(), surface.letterBounds(), surface.keyboardLayout.tag,
        quickPaste.pendingInput)
    if (decodingSwipeRevision == revision) {
        if (queuedSwipes.size < 4) queuedSwipes.addLast(request)
        return
    }
    queuedSwipes.clear()
    startSwipe(request)
}

private fun KeyboardService.finishSwipe(rev: Long, continueQueue: Boolean) {
    if (decodingSwipeRevision != rev) return
    decodingSwipeRevision = null
    if (!continueQueue || revision != rev) queuedSwipes.clear()
    queuedSwipes.removeFirstOrNull()?.let(::startSwipe)
}

private fun KeyboardService.startSwipe(request: SwipeRequest) {
    if (!backspace.release(currentInputConnection)) return
    val language = surface.keyboardLayout.tag
    if (!visible || password || !surface.acceptsWordSwipes || request.language != language) {
        queuedSwipes.clear()
        return
    }
    val field = captureEditor() ?: return
    val ic = field.connection
    clearEditorAction()
    val session = field.epoch
    val rev = ++revision
    val lookup = isKeyboardLookup(currentInputEditorInfo)
    val (selection, context) = EditorOps.swipeStart(ic, readContext = language == "ru" && !lookup && !privateMode)
    decodingSwipeRevision = rev
    val readLearnedWords = canReadLearnedWords()
    val shortcuts = canUseSystemDictionary()
    val prefs = Appearance.prefs(this)
    val filter = prefs.getBoolean(KeyboardPreferences.PROFANITY, true)
    val history = if (context.isEmpty()) emptyList() else precedingWords(context)
    val upper = surface.upper; val allCaps=capsLock;val userCase=shift||capsLock; status = "Распознаю слово…"; refreshBar()
    val inputType = currentInputEditorInfo?.inputType ?: 0
    val alignSearch = language == "ru" &&
        KeyboardTextContext.allowsSearchSwipeAlignment(inputType, lookup, privateMode)
    val dictionary = systemWords(language)
    val measure = android.util.Log.isLoggable("GovorunSwipeTiming", android.util.Log.DEBUG)
    val queuedAt = if (measure) SystemClock.uptimeMillis() else 0
    decodeWorker.execute {
        val started = if (measure) SystemClock.uptimeMillis() else 0
        val displayName = properNames.formatter(language, inputType)
        val engine = if (prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true))
            withSwipeDecoder { swipeSession.engine(language) } else null
        val allowed: (String) -> Boolean = { suggestionFilter.visible(it, filter) }
        val alphabet = if (language == "ru") GestureInput.ALPHABET else GestureInput.ENGLISH_ALPHABET
        val explicitWords = dictionary.swipeCandidates(alphabet, swipeEndpointKeys(request.points.first(), request.bounds),
            swipeEndpointKeys(request.points.last(), request.bounds), includeShortcuts = shortcuts) {
            allowed(it) && !KeyboardLearning.ignored(this, it)
        }.toSet()
        val decodingAt = if (measure) SystemClock.uptimeMillis() else 0
        val decoded = engine?.let { withSwipeDecoder {
            val prose = !lookup && KeyboardTextContext.allowsTypedCorrection(inputType)
            it.decodeTextSwipe(request.points, request.bounds, readLearnedWords, history, explicitWords.toList(),
                scoring = { typedSuggestions.swipeScoring }, prose = prose, alignSearch = alignSearch, permitted = allowed)
        } }
        val decodedAt = if (measure) SystemClock.uptimeMillis() else 0
        val anchorWord by lazy(LazyThreadSafetyMode.NONE) { swipeAnchorWord(request.points, request.bounds) }
        val deliberateShortcut = if (decoded != null && shortcuts && explicitWords.any(dictionary::hasSwipeShortcut)) {
            anchorWord?.takeIf { it in explicitWords && dictionary.hasSwipeShortcut(it) }
        } else null
        val guesses = decoded.visibleSwipeWords(deliberateShortcut, allowed)
        val recognized = guesses.firstOrNull()
        // For a short, exact gesture, ordinary completions are more useful than near matches.
        val exactShortSwipe = language == "ru" && recognized?.length == 3 && recognized == anchorWord
        val completions = if ((lookup || exactShortSwipe) && recognized != null)
            withSwipeDecoder { engine?.lookupCompletions(recognized, readLearnedWords, allowed) }.orEmpty() else emptyList()
        val spelling = decoded?.alternateSpelling?.takeIf { decoded.words.firstOrNull() == recognized && allowed(it) }
        val callbackAt = if (measure) SystemClock.uptimeMillis() else 0
        main.post {
            val mainAt = if (measure) SystemClock.uptimeMillis() else 0
            surface.swipePreview?.finished(rev)
            if (measure) android.util.Log.d("GovorunSwipeTiming",
                "gesture lift=${request.points.last().time.toLong()} queued=$queuedAt " +
                    "pre=${queuedAt - request.points.last().time.toLong()} wait=${started - queuedAt} " +
                    "init=${decodingAt - started} decode=${decodedAt - decodingAt} " +
                    "finish=${callbackAt - decodedAt} main=${mainAt - callbackAt}")
            if (!prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true)) {
                if (session == epoch && rev == revision) { status = "Готово"; refreshBar() }
                finishSwipe(rev, false)
                return@post
            }
            lastDecodeRejection = when {
                session != epoch -> 1; rev != revision -> 2; !visible -> 3
                !ownsEditor(field) -> 4; else -> 0
            }
            val currentDictionary = systemWords(language)
            val words = guesses.filter { !KeyboardLearning.ignored(this, it) &&
                (it !in explicitWords || currentDictionary.contains(it) || shortcuts && currentDictionary.hasSwipeShortcut(it)) }
            val prefix = if (lastDecodeRejection != 0) null
                else if (words.isEmpty()) EditorOps.SwipePrefix().takeIf { EditorOps.position(ic) == selection }
                else EditorOps.swipeCommitPrefix(ic, selection, currentInputEditorInfo?.inputType ?: 0, language == "ru")
            if (prefix == null) {
                if (lastDecodeRejection == 0) lastDecodeRejection = 5
                if (session == epoch && rev == revision) { status = "Поле изменилось — повторите жест"; refreshBar() }
                finishSwipe(rev, false)
                return@post
            }
            if (words.isEmpty()) {
                status = if (decoded == null) "Свайп недоступен. Можно печатать по буквам"
                    else "Слово не распознано — повторите жест или напечатайте"
                refreshBar()
                finishSwipe(rev, decoded != null)
                return@post
            }
            val capitalize = upper || (prefix.sentenceStart && Appearance.prefs(this).getBoolean(KeyboardPreferences.CAPITALS, true))
            val chosen = words.first()
            val expansion = if (shortcuts) currentDictionary.shortcutExpansion(chosen) else null
            fun format(word: String): String {
                if (word == chosen && expansion != null) return expansion
                if (allCaps) return word.uppercase(java.util.Locale.ROOT)
                val display = if (word in explicitWords) word else displayName(word)
                return if (capitalize) display.replaceFirstChar(Char::uppercase) else display
            }
            val completionStrip = lookup || completions.size > 1
            val displayOrder = if (completionStrip && chosen == recognized) {
                (listOf(chosen) + completions).filterNot { KeyboardLearning.ignored(this, it) }
                    .distinctBy { it.lowercase(java.util.Locale.ROOT) }.take(MAX_KEYBOARD_SUGGESTIONS)
            } else words
            val displayed = displayOrder.sortedBy { suggestionFilter.demoted(it, chosen) }
            val alternatives = if (completionStrip) words.filter { candidate -> displayed.none { it.equals(candidate, true) } }
                .sortedBy { suggestionFilter.demoted(it) } else emptyList()
            val formatted = displayed.map(::format).distinct()
            val inserted = prefix.text + formatted.first()
            if (ic.commitText(inserted, 1)) {
                quickPaste.inputCommitted(request.pasteOffer)
                if (measure) android.util.Log.d("GovorunSwipeTiming",
                    "commit lift=${request.points.last().time.toLong()} editor=${SystemClock.uptimeMillis() - mainAt}")
                typedSuggestions.cancel()
                pendingTypedSuggestions = false
                reviseWord = false
                inputMeter.swipeWord(formatted.first())
                val position = EditorOps.position(ic)
                if (voice.canEditRecordingField) dictationTarget?.recordEditorEdit(ic, position)
                val end = position?.first
                val baseline = decoded?.baseline?.takeIf { learningAllowed() && allowed(it) }
                val undo = end?.let { SwipeUndo(inserted, it, session, ic, language, baseline) }
                wordEdit.committed(formatted.first(), end, undo, baseline)
                continueTypingEdit(inserted.codePointCount(0, inserted.length), end)
                val show = lookup || !privateMode || KeyboardTextContext.allowsDictionarySuggestions(inputType)
                val visibleSpelling = spelling?.takeIf { show && chosen == recognized && !KeyboardLearning.ignored(this, it) }
                val offered = displayed + alternatives + listOfNotNull(visibleSpelling)
                suggestions.offer = SuggestionOffer(
                    words = if (show) formatted else emptyList(),
                    committedSwipe = formatted.first().takeIf { show },
                    swipeAlternatives = if (show) alternatives.map(::format) else emptyList(),
                    alternateSpelling = visibleSpelling?.let(::format),
                    learningWords = if (privateMode) emptyMap() else offered.associateBy(::format) {
                        when {
                            it == chosen && expansion != null -> expansion
                            userCase && it !in explicitWords -> format(it)
                            else -> it
                        }
                    },
                    systemWords = if (show) offered.filter { it in explicitWords || it == chosen && expansion != null }
                        .mapTo(mutableSetOf(), ::format) else emptySet(),
                )
                shift = false; status = "Готово"; refreshCase(); refreshBar()
                scheduleAlias(ic)
                finishSwipe(rev, true)
            } else { status = "Поле не приняло слово"; refreshBar(); finishSwipe(rev, false) }
        }
    }
}
