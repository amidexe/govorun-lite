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

    private data class Insertion(val connection: InputConnection, val end: Int, val text: String) {
        val start get() = end - text.length

        fun matches(ic: InputConnection): Boolean {
            if (ic !== connection) return false
            val around = EditorCommands.surrounding(ic, text.length, 0) ?: return false
            val cursor = around.selectionEnd
            val from = cursor - text.length
            return around.selectionStart == cursor && around.offset + cursor == end && from >= 0 &&
                TextUtils.equals(around.text.subSequence(from, cursor), text)
        }
    }

    private data class PendingLearning(val insertion: Insertion, val context: LearningContext)
    private val insertions = ArrayDeque<Insertion>()
    private var removed: Insertion? = null
    private var continuingDictation = false
    private var pending: PendingLearning? = null
    private var finalCommitted = false
    val hasInsertion get() = insertions.isNotEmpty() || removed != null

    fun beginDictation() { continuingDictation = false }

    fun insert(ic: InputConnection, text: String, kind: DictationInsertionKind, allowUndo: Boolean,
               learning: (() -> LearningContext)?, processing: Boolean): String? {
        val before = ic.getTextBeforeCursor(1, 0)?.lastOrNull()
        val space = !text.startsWith('\n') && ic.getSelectedText(0).isNullOrEmpty() &&
            before != null && !before.isWhitespace() && before !in "([«"
        val inserted = if (space) " $text" else text
        val tracked = kind != DictationInsertionKind.UNTRACKED
        val cursor = if (tracked && (allowUndo || learning != null)) caret(ic) else null
        val prior = pending?.takeIf { it.insertion.end == cursor && it.insertion.matches(ic) }
        val previous = cursor?.let { end -> insertions.lastOrNull()?.takeIf { it.end == end && it.matches(ic) } }
        if (!ic.commitText(inserted, 1)) return null
        pending = if (cursor != null && learning != null) {
            val context = learning()
            val prefix = prior?.takeIf { it.context == context }?.insertion?.text.orEmpty()
            track(ic, cursor + inserted.length, inserted, context, prefix)
        } else null
        removed = null
        if (!allowUndo || cursor == null || kind == DictationInsertionKind.SUFFIX && previous == null) {
            forgetInsertion()
        } else {
            if (previous == null) insertions.clear()
            val end = cursor + inserted.length
            if (previous != null && continuingDictation) {
                insertions.removeLast()
                insertions.addLast(previous.copy(end = end, text = previous.text + inserted))
            } else {
                if (insertions.size == 4) insertions.removeFirst()
                insertions.addLast(Insertion(ic, end, inserted))
            }
            continuingDictation = true
        }
        finalCommitted = kind == DictationInsertionKind.FINAL && processing
        return inserted
    }

    fun canRestore(ic: InputConnection?) = removed?.connection === ic && removed != null
    fun canDeleteWhileFinishing(ic: InputConnection?) =
        finalCommitted && insertions.lastOrNull()?.connection === ic && insertions.isNotEmpty()

    fun delete(ic: InputConnection, release: () -> Boolean): Boolean {
        val edit = insertions.lastOrNull()?.takeIf { it.connection === ic } ?: return false
        if (!release() || !EditorCommands.batch(ic) {
                edit.matches(ic) && ic.deleteSurroundingText(edit.text.length, 0)
            }) return false
        pending = null
        insertions.removeLast()
        removed = edit
        continuingDictation = false
        return true
    }

    fun restore(ic: InputConnection, learning: () -> LearningContext?): Boolean {
        val edit = removed?.takeIf { it.connection === ic } ?: return false
        if (caret(ic) != edit.start || !ic.commitText(edit.text, 1)) return false
        insertions.addLast(edit)
        removed = null
        learning()?.let { pending = track(ic, edit.end, edit.text, it, "") }
        return true
    }

    fun discardMovedRestore(ic: InputConnection?, start: Int, end: Int): Boolean {
        val edit = removed?.takeIf { it.connection === ic } ?: return false
        if ((start == edit.start && end == edit.start) || caret(edit.connection) == edit.start) return false
        removed = null
        return true
    }

    fun takeKeptText(ic: InputConnection?, allowed: () -> Boolean): KeptText? {
        val kept = pending ?: return null
        pending = null
        if (ic == null || !allowed() || !kept.insertion.matches(ic)) return null
        return KeptText(kept.insertion.text, kept.context)
    }

    fun forgetInsertion() {
        insertions.clear()
        removed = null
        continuingDictation = false
    }
    fun forgetLearning() { pending = null }
    fun finishProcessing() { finalCommitted = false }
    fun reset() {
        forgetInsertion()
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
