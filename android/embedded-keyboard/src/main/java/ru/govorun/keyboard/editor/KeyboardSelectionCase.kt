// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.icu.text.CaseMap
import android.icu.text.Edits
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.ParagraphStyle
import android.text.style.SuggestionSpan
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import java.util.Locale
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.ui.observeSelectionForTextEdit
import ru.govorun.keyboard.ui.refreshBar

/** Each tap derives the next case from the selection that the editor currently owns. */
internal fun KeyboardService.cycleSelectionCase(connection: InputConnection): Boolean {
    val fieldType = currentInputEditorInfo?.inputType?.and(InputType.TYPE_MASK_CLASS)
    if (password || voice.active || fieldType != InputType.TYPE_CLASS_TEXT) return false
    val snapshot = EditorCommands.surrounding(connection, 0, 0, InputConnection.GET_TEXT_WITH_STYLES) ?: return false
    val start = snapshot.selectionStart
    val end = snapshot.selectionEnd
    if (start == end) return false
    val left = minOf(start, end)
    val selected = snapshot.text.subSequence(left, maxOf(start, end))
    val replacement = nextSelectionCase(selected) ?: return true
    val range = snapshot.offset + start to snapshot.offset + end
    // Some editors sort the bounds in SurroundingText but report the active end in onUpdateSelection.
    val extracted = connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 1 }, 0)
    val reportedRange = extracted?.let { it.startOffset + it.selectionStart to it.startOffset + it.selectionEnd }
    val reversed = range.second to range.first
    val direction = reportedRange?.takeIf { it == range || it == reversed }
        ?: editing.selection?.takeIf { it == range || it == reversed } ?: range
    val backwards = direction.first > direction.second
    EditorCommands.batch(connection) {
        if (!backspace.release(connection)) return@batch
        connection.finishComposingText()
        val live = EditorCommands.surrounding(connection, 0, 0) ?: return@batch
        if ((live.offset + live.selectionStart to live.offset + live.selectionEnd) != range) return@batch
        val liveText = live.text.subSequence(minOf(live.selectionStart, live.selectionEnd), maxOf(live.selectionStart, live.selectionEnd))
        if (!selected.toString().contentEquals(liveText)) return@batch
        if (!connection.commitText(replacement, 1)) return@batch
        val from = snapshot.offset + left
        val to = from + replacement.length
        // An input filter may have changed the length or refused the edit.
        val anchor = if (backwards) to else from
        val caret = if (backwards) from else to
        val restored = editorSelection(connection) == (to to to) && connection.setSelection(anchor, caret)
        resetShift()
        resetTextImprovement()
        afterToolEdit()
        if (restored && observeSelectionForTextEdit(anchor, caret)) refreshBar()
    }
    return true
}

private fun nextSelectionCase(selected: CharSequence): CharSequence? {
    val source = selected.toString()
    val locale = Locale.ROOT
    val lower = source.lowercase(locale)
    val upper = source.uppercase(locale)
    if (lower == upper) return null
    val title = CaseMap.toTitle().adjustToCased()
    val edits = Edits()
    val result = StringBuilder()
    when {
        source == upper -> CaseMap.toLower().apply(locale, source, result, edits)
        source == lower -> title.apply(locale, null, source, result, edits)
        source == title.apply(locale, null, source) -> CaseMap.toUpper().apply(locale, source, result, edits)
        else -> CaseMap.toLower().apply(locale, source, result, edits)
    }
    if (selected !is Spanned) return result.toString()
    val styled = SpannableString(result)
    val indices = edits.fineIterator
    for (span in selected.getSpans(0, selected.length, Any::class.java)) {
        val flags = selected.getSpanFlags(span)
        if ((span is CharacterStyle || span is ParagraphStyle) && span !is SuggestionSpan && flags and Spanned.SPAN_COMPOSING == 0) {
            styled.setSpan(span, indices.destinationIndexFromSourceIndex(selected.getSpanStart(span)),
                indices.destinationIndexFromSourceIndex(selected.getSpanEnd(span)), flags)
        }
    }
    return styled
}
