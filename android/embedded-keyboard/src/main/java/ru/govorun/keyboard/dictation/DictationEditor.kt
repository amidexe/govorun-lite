// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.dictation

import android.text.TextUtils
import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.DictationInsertionKind
import ru.govorun.keyboard.KeyboardEditTarget
import ru.govorun.keyboard.editor.editorSelection
import ru.govorun.keyboard.editor.EditorTarget

internal fun confirmedDictationMove(notified: Int?, current: Pair<Int, Int>?) =
    notified != null && notified >= 0 && current != null && current.first == notified && current.second == notified

internal class DictationTarget(initial: EditorTarget, private var selection: Pair<Int, Int>?,
                                previous: KeyboardEditTarget? = null, val pasteOffer: Long? = null) {
    var previousInsertion = previous?.takeIf { selection == (it.end to it.end) }
        private set
    val recordingEpoch = initial.epoch
    var field = initial
        private set
    private var allowUnknownCaret = selection == null
    private var untouchedEmpty = selection == (0 to 0) && emptyAtStart(initial.connection)

    // Fail closed on partial snapshots. A cursor at zero can also precede nonempty text.
    private fun emptyAtStart(ic: InputConnection) = try {
        val around = ic.getSurroundingText(1, 1, 0)
        around != null && around.offset == 0 && around.selectionStart == 0 &&
            around.selectionEnd == 0 && around.text.isEmpty()
    } catch (_: RuntimeException) {
        false
    }

    fun resumeEmptyField(next: EditorTarget): Boolean {
        if (!untouchedEmpty || !field.sameViewAs(next) || !emptyAtStart(next.connection)) return false
        field = next
        return true
    }

    private var movedCaret: Int? = null

    // A selection callback can arrive before the editor snapshot catches up. Keep only the
    // latest collapsed caret and verify it on delivery, without another synchronous editor read.
    fun noticeCaret(start: Int, end: Int) {
        movedCaret = start.takeIf { it >= 0 && it == end }
        if (movedCaret == null) allowUnknownCaret = false
    }

    fun acceptsCaret(): Boolean {
        if (field.epoch != recordingEpoch && untouchedEmpty) return emptyAtStart(field.connection)
        if (selection == null && movedCaret == null) return allowUnknownCaret
        val current = editorSelection(field.connection) ?: return false
        if (current == selection) return true
        if (!confirmedDictationMove(movedCaret, current)) return false
        recordEditorEdit(field.connection, current)
        return true
    }

    fun committed(text: String): Int? {
        previousInsertion = null
        movedCaret = null
        untouchedEmpty = false
        val (start, end) = selection ?: return null
        val caret = minOf(start, end) + text.length
        selection = caret to caret
        return caret
    }

    fun recordEditorEdit(connection: InputConnection, position: Pair<Int, Int>? = editorSelection(connection)) {
        if (field.connection !== connection) return
        previousInsertion = null
        movedCaret = null
        untouchedEmpty = false
        // After a manual edit, never replace an unexpected selection or assume a missing caret is safe.
        allowUnknownCaret = false
        selection = position?.takeIf { it.first == it.second }
    }
}

/** The insertion, undo and learning data belong to the editor that accepted the transcript. */
internal class DictationEditor {
    data class LearningContext(val language: String, val generation: Long)
    data class KeptText(val text: String, val context: LearningContext)

    private data class Insertion(val connection: InputConnection, val end: Int, val text: String,
                                 val canRestore: Boolean = true) {
        val start get() = end - text.length

        fun matches(ic: InputConnection, selected: Boolean = false): Boolean {
            if (ic !== connection) return false
            val around = EditorCommands.surrounding(ic, if (selected) 0 else text.length, 0) ?: return false
            val cursor = around.selectionEnd
            val from = cursor - text.length
            val expectedStart = if (selected) from else cursor
            return around.selectionStart == expectedStart && around.offset + cursor == end && from >= 0 &&
                TextUtils.equals(around.text.subSequence(from, cursor), text)
        }
    }

    private data class PendingLearning(val insertion: Insertion, val context: LearningContext)
    private val insertions = ArrayDeque<Insertion>()
    private var removed: Insertion? = null
    private var preview: Insertion? = null
    private var pendingHighlight: Insertion? = null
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
        val cursor = if (allowUndo || tracked && learning != null) caret(ic) else null
        val prior = pending?.takeIf { it.insertion.end == cursor && it.insertion.matches(ic) }
        val previous = cursor?.takeIf { tracked }?.let { end ->
            insertions.lastOrNull()?.takeIf { it.end == end && it.matches(ic) }
        }
        if (!ic.commitText(inserted, 1)) return null
        pending = if (tracked && cursor != null && learning != null) {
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
                insertions.addLast(Insertion(ic, end, inserted, canRestore = tracked))
            }
            continuingDictation = tracked
        }
        finalCommitted = kind == DictationInsertionKind.FINAL && processing
        return inserted
    }

    fun canRestore(ic: InputConnection?) = removed?.connection === ic && removed != null
    fun hasDeletionTarget(ic: InputConnection?) = ic != null && insertions.lastOrNull()?.connection === ic
    fun canDeleteWhileFinishing(ic: InputConnection?) = finalCommitted && hasDeletionTarget(ic)

    fun selectForDeletion(ic: InputConnection): Boolean {
        val edit = insertions.lastOrNull() ?: return false
        if (preview != null || edit.text.isEmpty() || !edit.matches(ic)) return false
        preview = edit
        pendingHighlight = edit
        if (ic.setSelection(edit.start, edit.end)) return true
        pendingHighlight = null
        preview = null
        return false
    }

    fun isPreviewSelection(start: Int, end: Int): Boolean =
        preview?.let { it.start == start && it.end == end } == true

    // A quick drag can finish before the editor reports the highlight. Its reversal
    // restores the original caret and should not start a new word lookup.
    fun consumePreviewUpdate(ic: InputConnection?, oldStart: Int, oldEnd: Int, start: Int, end: Int): Boolean {
        val edit = pendingHighlight ?: return false
        if (edit.connection !== ic) return false
        if (start == edit.start && end == edit.end && (preview === edit || !edit.matches(ic, selected = true))) {
            return true
        }
        pendingHighlight = null
        return oldStart == edit.start && oldEnd == edit.end && start == edit.end && end == edit.end
    }

    fun finishDeletion(ic: InputConnection?, commit: Boolean): Boolean {
        val edit = preview ?: return false
        preview = null
        if (ic == null || edit.connection !== ic) return false
        val deleted = EditorCommands.batch(ic) {
            if (!edit.matches(ic, selected = true)) return@batch false
            if (commit && insertions.lastOrNull() === edit && ic.commitText("", 1)) return@batch true
            ic.setSelection(edit.end, edit.end)
            false
        }
        if (!deleted) return false
        pending = null
        insertions.removeLast()
        removed = edit.takeIf { it.canRestore }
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
        preview = null
        pendingHighlight = null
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
