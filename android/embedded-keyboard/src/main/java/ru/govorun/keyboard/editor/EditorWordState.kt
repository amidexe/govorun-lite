// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands
import ru.govorun.input.WordComposition
import ru.govorun.keyboard.EditorOps

/** Word covered by the current suggestion and the edits that can still be undone in this field. */
internal class EditorWordState {
    var word: String? = null
        private set
    var end: Int? = null
        private set
    var suffix = ""
        private set
    var baseline: String? = null
        private set
    var undo: SwipeUndo? = null
        private set
    var needsSeparator = false
        private set
    var replacement: ManualReplacement? = null

    // A deliberate edit ends one-tap swipe undo, but the next word still needs a space.
    fun acceptSwipe() { undo = null }

    fun track(word: String, end: Int?, suffix: String = "") {
        this.word = word
        this.end = end
        this.suffix = suffix
        baseline = null
    }

    fun committed(word: String, end: Int?, undo: SwipeUndo?, baseline: String? = null) {
        track(word, end)
        this.baseline = baseline
        this.undo = undo
        needsSeparator = true
    }

    fun replaceTrackedWord(connection: InputConnection, inserted: String): Boolean {
        val previous = word ?: return false
        val caret = end ?: return false
        return EditorCommands.batch(connection) {
            WordComposition.replaceAtEnd(connection, previous, inserted, caret + suffix.length)
        }
    }

    /** Null delegates to ordinary Backspace. False means the editor rejected a whole-word undo. */
    fun undoSwipe(connection: InputConnection, epoch: Long, learningAllowed: () -> Boolean,
                  release: () -> Boolean): Boolean? {
        val edit = undo ?: return null
        val previous = word
        if (edit.editor != epoch || edit.connection !== connection ||
            EditorOps.position(connection) != (edit.end to edit.end) ||
            !connection.getSelectedText(0).isNullOrEmpty() ||
            connection.getTextBeforeCursor(edit.text.length, 0)?.toString() != edit.text) return null
        if (!release() || !connection.deleteSurroundingText(edit.text.length, 0)) return false
        if (previous != null && learningAllowed()) {
            val pending = ManualReplacement(edit.language, epoch, connection, edit.end - edit.text.length,
                edit.text.dropLast(previous.length), edit.baseline)
            replacement = pending.takeIf { it.matches(epoch, connection) }
        }
        return true
    }

    fun clear(keepReplacement: Boolean = false) {
        word = null
        end = null
        suffix = ""
        baseline = null
        undo = null
        needsSeparator = false
        if (!keepReplacement) replacement = null
    }
}

internal data class SwipeUndo(
    val text: String,
    val end: Int,
    val editor: Long,
    val connection: InputConnection,
    val language: String,
    val baseline: String?,
)

internal data class ManualReplacement(
    val language: String,
    val editor: Long,
    val connection: InputConnection,
    val start: Int,
    val prefix: String,
    val baseline: String?,
    val prefixInserted: Boolean = false,
    val text: String = "",
    val learnedText: String = "",
) {
    val expectedText get() = (if (prefixInserted) prefix else "") + text
    val end get() = start + expectedText.length

    fun matches(epoch: Long, current: InputConnection): Boolean =
        editor == epoch && connection === current && EditorOps.position(current) == (end to end) &&
            current.getSelectedText(0).isNullOrEmpty() &&
            (expectedText.isEmpty() || current.getTextBeforeCursor(expectedText.length, 0)?.toString() == expectedText)

}
