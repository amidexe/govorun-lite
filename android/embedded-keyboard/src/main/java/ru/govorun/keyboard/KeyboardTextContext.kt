// SPDX-License-Identifier: MIT
package ru.govorun.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import ru.govorun.keyboard.ui.isKeyboardPasswordInput
import ru.govorun.keyboard.suggestions.PersonalSpellings
import ru.govorun.keyboard.suggestions.isUnlistedRussianNameContext

internal object KeyboardTextContext {
    private val words = Regex("[\\p{L}]+")
    data class Context(val history: List<String>, val opening: Boolean, val allowsPersonalContinuations: Boolean,
                       val lookup: Boolean = false, val personalHistory: List<String> = emptyList(),
                       val predictionHistory: List<String> = history, val contextualPrefixHistory: String = "")

    fun analyze(before: String, prefix: String, type: Int, reachesStart: Boolean): Context {
        val empty = Context(emptyList(), false, false)
        if (!allowsDictionarySuggestions(type)) return empty
        when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> return empty
        }
        val committed = before.dropLast(prefix.length)
        val boundary = committed.indexOfLast { it in ".!?…\n\r" }
        val local = committed.substring(boundary + 1)
        val matches = words.findAll(local).toList()
        val sentence = matches.map { it.value }
        val typedHistory = if (matches.isNotEmpty())
            local.substring(matches[maxOf(0, matches.size - 10)].range.first).trim()
        else ""
        return Context(sentence.takeLast(2), sentence.size in 1..2 && (reachesStart || boundary >= 0),
            allowsPersonalContinuations(type), personalHistory = personalHistory(committed, reachesStart),
            predictionHistory = sentence.takeLast(3), contextualPrefixHistory = typedHistory)
    }

    fun allowsDictionarySuggestions(type: Int): Boolean {
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        if (type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0) return true
        // Some note editors also request autocorrection in ordinary multiline text.
        val prose = InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        return type and prose == prose && type and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_NORMAL &&
            type and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE == 0
    }

    fun isAddressSearch(editor: EditorInfo?): Boolean {
        if (editor == null || editor.inputType and InputType.TYPE_MASK_VARIATION != InputType.TYPE_TEXT_VARIATION_URI) return false
        val action = editor.imeOptions and EditorInfo.IME_MASK_ACTION
        return action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO
    }

    fun allowsWordStrip(type: Int): Boolean {
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT || isKeyboardPasswordInput(type)) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> false
            else -> true
        }
    }

    fun isAddressField(type: Int): Boolean = when (type and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> true
        else -> false
    }

    private fun proseVariation(type: Int) = when (type and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
        InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
        InputType.TYPE_TEXT_VARIATION_PERSON_NAME, InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS -> true
        else -> false
    }

    private fun structuredWordVariation(type: Int) = when (type and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_FILTER, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        InputType.TYPE_TEXT_VARIATION_PHONETIC -> true
        else -> false
    }

    private fun requestsCorrection(type: Int) = type and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0

    fun allowsTypedCorrection(type: Int): Boolean = allowsDictionarySuggestions(type) &&
        (proseVariation(type) || (requestsCorrection(type) &&
            (structuredWordVariation(type) || isAddressField(type))))

    // Chromium can set NO_SUGGESTIONS and AUTO_CORRECT together. The former limits
    // dictionary features, but should not cancel a spelling fix on an isolated word.
    fun spellingOnly(type: Int): Boolean =
        type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !allowsDictionarySuggestions(type) &&
            (proseVariation(type) || (structuredWordVariation(type) && requestsCorrection(type)))

    fun allowsSpelling(type: Int) = allowsTypedCorrection(type) || spellingOnly(type)

    // A gesture is an explicit request to decode a word. Search can use
    // its shape without reading prior text or enabling spelling corrections.
    fun allowsSearchSwipeAlignment(type: Int, lookup: Boolean, privateMode: Boolean): Boolean {
        if (!lookup || privateMode || !allowsWordStrip(type)) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_FILTER,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
            else -> false
        }
    }

    fun correctionDelimiter(value: String, enterAction: Int?, address: Boolean, punctuation: String?): String? =
        when (value) {
            "Пробел" -> " "
            "↵" -> if (enterAction == null) "\n" else null
            ".", ",", "!", "?", ";", ":" -> if (address) null else punctuation ?: value
            else -> null
        }

    fun isQueryWord(text: CharSequence, start: Int, end: Int): Boolean =
        end - start >= 3 && (start == 0 || text[start - 1].isWhitespace()) &&
            (end == text.length || text[end].isWhitespace())

    fun allowsPersonalContinuations(type: Int): Boolean {
        if (!allowsDictionarySuggestions(type) || type and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE != 0) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
            else -> false
        }
    }

    // NO_PERSONALIZED_LEARNING controls writes. Recognizing a word the user is entering is read-only.
    fun allowsPersonalVocabulary(editor: EditorInfo?): Boolean {
        val type = editor?.inputType ?: return false
        return type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !isKeyboardPasswordInput(type)
    }

    fun allowsPersonalLearning(editor: EditorInfo?): Boolean = editor != null &&
        editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 &&
        allowsPersonalContinuations(editor.inputType) && !isKeyboardLookup(editor)

    private val dictatedTokens = Regex("\\S+|[\r\n]+")

    fun dictatedTransitions(text: String, accept: (List<String>, String) -> Unit) {
        val history = ArrayDeque<String>(3)
        for (match in dictatedTokens.findAll(text)) {
            val token = match.value
            val word = token.trimEnd('.', ',', '!', '?', ';', ':', '…')
            if (word.isEmpty() || word.length > 24 || !(word.all(Char::isLetter) || isSingleDigit(word))) {
                history.clear()
                continue
            }
            if (history.isNotEmpty()) accept(history.toList(), word)
            if (token.last() in ".!?;…") history.clear() else {
                if (history.size == 3) history.removeFirst()
                history.addLast(word)
            }
        }
    }

    fun isSingleDigit(word: CharSequence) = word.length == 1 && word[0] in '0'..'9'

    fun isJoinedName(word: String): Boolean =
        word.length <= 24 && word.count { it == '-' } == 1 && word.split('-').all(::isUnlistedRussianNameContext)

    fun nameContextLength(history: List<String>): Int? = when {
        history.lastOrNull()?.let(::isJoinedName) == true -> 1
        history.size >= 2 && history.takeLast(2).all(::isUnlistedRussianNameContext) -> 2
        else -> null
    }

    /** Keep code candidates whole. PersonalVocabulary checks them against saved spellings. */
    fun personalHistory(before: CharSequence, reachesStart: Boolean): List<String> {
        if (before.isEmpty() || !before.last().isWhitespace()) return emptyList()
        val history = ArrayList<String>(3)
        var end = before.length
        repeat(3) {
            while (end > 0 && before[end - 1].isWhitespace()) {
                if (before[end - 1] == '\n' || before[end - 1] == '\r') return history.asReversed()
                end--
            }
            var start = end
            while (start > 0 && !before[start - 1].isWhitespace()) start--
            if (start == end || start == 0 && !reachesStart || end - start > 32) return history.asReversed()
            val word = before.subSequence(start, end).toString()
            val code = if (word.any(Char::isDigit)) {
                val text = before.subSequence(0, end)
                PersonalSpellings.codeAtEnd(text, reachesStart, russian = true)
                    ?: PersonalSpellings.codeAtEnd(text, reachesStart, russian = false)
            } else null
            if (code == null && !word.all(Char::isLetter) && !isSingleDigit(word) && !isJoinedName(word))
                return history.asReversed()
            history.add(code ?: word)
            end = if (code == null) start else end - code.length
        }
        return history.asReversed()
    }
}

fun isKeyboardLookup(editor: EditorInfo?): Boolean {
    if (editor == null || editor.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
    val action = editor.imeOptions and EditorInfo.IME_MASK_ACTION
    val variation = editor.inputType and InputType.TYPE_MASK_VARIATION
    if (variation == InputType.TYPE_TEXT_VARIATION_URI || variation == InputType.TYPE_TEXT_VARIATION_FILTER ||
        action == EditorInfo.IME_ACTION_SEARCH) return true
    val webProse = variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT &&
        editor.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0 &&
        KeyboardTextContext.allowsDictionarySuggestions(editor.inputType)
    return action == EditorInfo.IME_ACTION_GO && !webProse
}
