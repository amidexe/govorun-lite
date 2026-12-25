// SPDX-License-Identifier: MIT
package ru.govorun.input

import android.view.inputmethod.InputConnection
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.SurroundingText
import android.os.Build
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.ParagraphStyle
import android.text.style.SuggestionSpan
import android.text.style.UnderlineSpan

/** Explicit editor command: select the whole field, then replace it inside one batch. */
object EditorCommands {
    /** Android editors may support either snapshot API; unknown offsets must never become cursor positions. */
    fun surrounding(connection: InputConnection, before: Int, after: Int, flags: Int = 0): SurroundingText? {
        val current = connection.getSurroundingText(before, after, flags)
        if (current != null && current.offset >= 0 && current.selectionStart in 0..current.text.length &&
            current.selectionEnd in 0..current.text.length) return current
        return extractedSurrounding(connection, before, after, flags)
    }

    internal fun extractedSurrounding(connection: InputConnection, before: Int, after: Int, flags: Int = 0): SurroundingText? {
        val request = ExtractedTextRequest().apply {
            hintMaxChars = maxOf(before, after, 1)
            this.flags = flags
        }
        val old = connection.getExtractedText(request, 0) ?: return null
        val text = old.text ?: return null
        return if (old.startOffset >= 0 && old.selectionStart in 0..text.length && old.selectionEnd in 0..text.length)
            SurroundingText(text, old.selectionStart, old.selectionEnd, old.startOffset) else null
    }

    inline fun <T> batch(connection: InputConnection, edit: () -> T): T {
        connection.beginBatchEdit()
        return try { edit() } finally { connection.endBatchEdit() }
    }

    fun formatting(text: CharSequence): List<IntRange> = if (text is Spanned) {
        text.getSpans(0, text.length, Any::class.java).asSequence()
            .filter { it is ParagraphStyle || it is CharacterStyle && it !is SuggestionSpan }
            // An IME can temporarily underline the word at the caret while composing ordinary text.
            .filterNot { it is UnderlineSpan && text.getSpanFlags(it) and Spanned.SPAN_COMPOSING != 0 }
            .map { text.getSpanStart(it) until text.getSpanEnd(it) }
            .distinct().sortedWith(compareBy({ it.first }, { it.last })).toList()
    } else emptyList()

    fun replaceRange(connection: InputConnection, start: Int, end: Int, text: String,
                     originalStart: Int, originalEnd: Int, nextStart: Int, nextEnd: Int): Boolean = batch(connection) {
        val accepted = if (Build.VERSION.SDK_INT >= 34) connection.replaceText(start, end, text, 1, null)
        else {
            if (!connection.setSelection(start, end)) return@batch false
            connection.commitText(text, 1).also { if (!it) connection.setSelection(originalStart, originalEnd) }
        }
        if (accepted && (nextStart != start + text.length || nextEnd != nextStart)) {
            connection.setSelection(nextStart, nextEnd)
        }
        accepted
    }

    fun clearAll(connection: InputConnection, selectionStart: Int, selectionEnd: Int): Boolean {
        connection.beginBatchEdit()
        return try {
            if (!connection.finishComposingText() ||
                !connection.performContextMenuAction(android.R.id.selectAll)) false
            else connection.commitText("", 1).also { accepted ->
                if (!accepted) connection.setSelection(selectionStart, selectionEnd)
            }
        } finally { connection.endBatchEdit() }
    }
}
