// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.os.Handler
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import java.util.Locale
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.BackspaceEditing
import ru.govorun.swipecore.PersonalWords

/** IME adapter for HeliBoard-style history cancellation. It never reads a private field. */
internal class KeyboardLearning(private val context: Context, handler: Handler,
    private val execute: (() -> Unit) -> Unit) {
    private val pending = PendingHistory({ task, delay -> handler.postDelayed(task, delay) },
        handler::removeCallbacks, execute)
    private fun key(language: String, word: String) = language + ":" + word.lowercase(Locale.ROOT)

    fun remember(language: String, word: String, previous: String?, memory: PersonalWords, explicit: Boolean,
        delay: Long = PendingHistory.DELAY_MS, write: (Long) -> Unit) {
        if (!memory.accepts(word) || ignored(context, word)) return
        previous?.let { pending.cancel(key(language, it)) }
        val generation = memory.resetGeneration()
        val wordKey = key(language, word)
        if (explicit) {
            pending.cancel(wordKey)
            execute { write(generation) }
        } else pending.add(wordKey, delay) { write(generation) }
    }

    fun rememberTyped(connection: InputConnection, end: Int, language: String, word: String, write: () -> Unit) =
        pending.addTyped(connection, end, key(language, word), write)

    fun finishTyped(connection: InputConnection) = pending.finishTyped(connection)

    fun cancel(language: String, word: String) = pending.cancel(key(language, word))
    fun cancelTypedWord(language: String, word: String) = pending.cancelTypedWord(key(language, word))
    fun cancelTypedEdits(connection: InputConnection, start: Int = 0) = pending.cancelTypedEdits(connection, start)

    fun beforeEdit(connection: InputConnection, language: String, deletion: Boolean, letters: Boolean,
        composing: BackspaceEditing, beforeEdit: SurroundingText? = null, rapidPrefix: String? = null): SurroundingText? {
        if (pending.isEmpty()) return null
        if (letters && !deletion && rapidPrefix != null) {
            // This fresh word began at a verified boundary on both sides. Only its current
            // prefix could be an earlier pending word, regardless of the next letter.
            pending.cancel(key(language, rapidPrefix))
            pending.cancel(key(if (language == "ru") "en" else "ru", rapidPrefix))
            return null
        }
        if (letters && !deletion && composing.confirmedFreshPrefix(connection)?.let { !pending.hasWordStartingWith(it) } == true)
            return null
        val around = beforeEdit ?: connection.getSurroundingText(128, 128, 0)
        if (around == null || around.text.length > 512) { pending.clear(); return null }
        val text = around.text.toString()
        val start = minOf(around.selectionStart, around.selectionEnd)
        val end = maxOf(around.selectionStart, around.selectionEnd)
        if (start !in 0..text.length || end !in start..text.length) { pending.clear(); return null }
        if (deletion) {
            // Our own backspace may receive an expected selection callback. Cancel the edited occurrence here too.
            val editStart = if (start == end) (start - 1).coerceAtLeast(0) else start
            pending.cancelTypedEdits(connection, if (around.offset >= 0) around.offset + editStart else 0)
        }
        editedWords(text, start, end, deletion, letters).forEach {
            pending.cancel(key(language, it))
            pending.cancel(key(if (language == "ru") "en" else "ru", it))
        }
        return around.takeIf { it.offset >= 0 }
    }

    fun discardPending() = pending.clear()

    companion object {
        private const val HIDDEN = "keyboard_hidden_suggestions"

        fun hiddenWords(context: Context): Set<String> =
            Appearance.prefs(context).getStringSet(HIDDEN, emptySet()).orEmpty()

        fun ignored(context: Context, word: String) = word.lowercase(Locale.ROOT) in hiddenWords(context)

        @Synchronized fun setHidden(context: Context, word: String, hidden: Boolean) {
            val normalized = word.lowercase(Locale.ROOT)
            val existing = hiddenWords(context)
            val updated = if (hidden) existing + normalized else existing - normalized
            if (updated != existing) Appearance.prefs(context).edit().putStringSet(HIDDEN, updated).apply()
        }

        internal fun editedWords(text: String, start: Int, end: Int, deletion: Boolean, letters: Boolean): List<String> {
            if (start == end && !deletion && !letters) return emptyList()
            fun part(ch: Char) = ch.isLetter() || ch == '\'' || ch == '’' || ch == '-'
            var left = start
            var right = end
            if (start == end && deletion && (left == 0 || !part(text[left - 1]))) {
                while (left > 0 && !part(text[left - 1])) left--
                right = left
            } else if (start == end && !((left > 0 && part(text[left - 1])) ||
                    (right < text.length && part(text[right])))) return emptyList()
            while (left > 0 && part(text[left - 1])) left--
            while (right < text.length && part(text[right])) right++
            return Regex("[\\p{L}’'-]+").findAll(text.substring(left, right)).map { it.value }.toList()
        }
    }
}
