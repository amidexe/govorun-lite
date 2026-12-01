// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.dictation

import android.text.TextUtils
import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.DictationInsertionKind
import ru.govorun.keyboard.editor.editorSelection
import ru.govorun.keyboard.editor.EditorTarget

internal class DictationTarget(val field: EditorTarget, private var selection: Pair<Int, Int>?) {
    private val startedWithoutSelection = selection == null
    // Editors without location support still use the captured connection and field lifetime.
    fun acceptsCaret() = selection?.let { it == editorSelection(field.connection) } ?: startedWithoutSelection

    fun committed(text: String) {
        val (start, end) = selection ?: return
        val caret = minOf(start, end) + text.length
        selection = caret to caret
    }

    fun recordEditorEdit(connection: InputConnection) {
        if (field.connection === connection) selection = editorSelection(connection)
    }
}

/** The insertion, undo and learning data belong to the editor that accepted the transcript. */
internal class DictationEditor {
    data class LearningContext(val language: String, val generation: Long)
    data class KeptText(val text: String, val context: LearningContext)

    private data class Insertion(val connection: InputConnection, val end: Int, val text: String, val removed: Boolean = false) {
        val start get() = end - text.length

        fun matches(ic: InputConnection): Boolean {
            if (removed || ic !== connection) return false
            val around = EditorCommands.surrounding(ic, text.length, 0) ?: return false
            val cursor = around.selectionEnd
            val from = cursor - text.length
            return around.selectionStart == cursor && around.offset + cursor == end && from >= 0 &&
                TextUtils.equals(around.text.subSequence(from, cursor), text)
        }
    }

    private data class PendingLearning(val insertion: Insertion, val context: LearningContext)
    private var last: Insertion? = null
    private var pending: PendingLearning? = null
    private var finalCommitted = false
    val hasInsertion get() = last != null

    fun insert(ic: InputConnection, text: String, kind: DictationInsertionKind, allowUndo: Boolean,
               learning: (() -> LearningContext)?, processing: Boolean): String? {
        val before = ic.getTextBeforeCursor(1, 0)?.lastOrNull()
        val space = !text.startsWith('\n') && ic.getSelectedText(0).isNullOrEmpty() &&
            before != null && !before.isWhitespace() && before !in "([«"
        val inserted = if (space) " $text" else text
        val tracked = kind != DictationInsertionKind.UNTRACKED
        val cursor = if (tracked && (allowUndo || learning != null)) caret(ic) else null
        val prior = pending?.takeIf { it.insertion.end == cursor && it.insertion.matches(ic) }
        val previous = if (kind == DictationInsertionKind.SUFFIX && cursor != null)
            last?.takeIf { it.end == cursor && it.matches(ic) } else null
        if (!ic.commitText(inserted, 1)) return null
        pending = if (cursor != null && learning != null) {
            val context = learning()
            val prefix = prior?.takeIf { it.context == context }?.insertion?.text.orEmpty()
            track(ic, cursor + inserted.length, inserted, context, prefix)
        } else null
        last = cursor?.takeIf { allowUndo }?.let {
            val end = it + inserted.length
            if (kind == DictationInsertionKind.SUFFIX) previous?.copy(end = end, text = previous.text + inserted)
            else Insertion(ic, end, inserted)
        }
        finalCommitted = kind == DictationInsertionKind.FINAL && processing
        return inserted
    }

    fun canRestore(ic: InputConnection?) = last?.let { it.removed && it.connection === ic } == true
    fun canDeleteWhileFinishing(ic: InputConnection?) =
        finalCommitted && last?.let { !it.removed && it.connection === ic } == true

    fun delete(ic: InputConnection, release: () -> Boolean): Boolean {
        val edit = last?.takeIf { !it.removed && it.connection === ic } ?: return false
        if (!release() || !EditorCommands.batch(ic) { edit.matches(ic) && ic.deleteSurroundingText(edit.text.length, 0) }) return false
        pending = null
        last = edit.copy(removed = true)
        return true
    }

    fun restore(ic: InputConnection, learning: () -> LearningContext?): Boolean {
        val edit = last?.takeIf { it.removed && it.connection === ic } ?: return false
        if (caret(ic) != edit.start || !ic.commitText(edit.text, 1)) return false
        last = edit.copy(removed = false)
        learning()?.let { pending = track(ic, edit.end, edit.text, it, "") }
        return true
    }

    fun discardMovedRestore(ic: InputConnection?, start: Int, end: Int): Boolean {
        val edit = last?.takeIf { it.removed && it.connection === ic } ?: return false
        if ((start == edit.start && end == edit.start) || caret(edit.connection) == edit.start) return false
        last = null
        return true
    }

    fun takeKeptText(ic: InputConnection?, allowed: () -> Boolean): KeptText? {
        val kept = pending ?: return null
        pending = null
        if (ic == null || !allowed() || !kept.insertion.matches(ic)) return null
        return KeptText(kept.insertion.text, kept.context)
    }

    fun forgetInsertion() { last = null }
    fun forgetLearning() { pending = null }
    fun finishProcessing() { finalCommitted = false }
    fun reset() {
        last = null
        pending = null
        finalCommitted = false
    }

    private fun caret(ic: InputConnection) = EditorCommands.surrounding(ic, 0, 0)
        ?.takeIf { it.selectionStart == it.selectionEnd }?.let { it.offset + it.selectionStart }

    private fun track(ic: InputConnection, end: Int, inserted: String, context: LearningContext, prefix: String): PendingLearning? {
        val limit = 1024
        val tail = when {
            inserted.length > limit -> inserted.takeLast(limit).dropWhile { !it.isWhitespace() }
            prefix.length + inserted.length > limit -> prefix.takeLast(limit - inserted.length).dropWhile { !it.isWhitespace() } + inserted
            else -> prefix + inserted
        }
        return if (tail.isBlank()) null else PendingLearning(Insertion(ic, end, tail), context)
    }
}
