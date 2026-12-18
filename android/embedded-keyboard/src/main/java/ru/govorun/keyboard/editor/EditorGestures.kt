// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import ru.govorun.input.AospCursorState
import ru.govorun.keyboard.EditorOps
import kotlin.math.abs

internal class WordDeleteDrag {
    var count: Int? = null
        private set
    fun update(left: Float, vertical: Float, density: Float): Int? {
        val previous = count
        if (previous == null && (left <= 18 * density || left <= abs(vertical))) return null

        val first = 51 * density
        val second = 91 * density
        val step = 35.4f * density
        val next = when {
            left < first -> 0
            left < second -> 1
            else -> (2 + ((left - second) / step).toInt()).coerceAtMost(16)
        }
        // Keep the current fragment selected through a small reversal around its boundary.
        val stable = if (previous != null && previous > next) {
            val boundary = if (previous == 1) first else second + (previous - 2) * step
            if (left >= boundary - 4 * density) previous else next
        } else next
        count = stable
        return stable
    }

    fun reset() { count = null }
}

/** Selections and repeat actions belong to the field in which the gesture began. */
internal class EditorGestures {
    private class CursorSession(val epoch: Long, val connection: InputConnection)

    private data class DeletePreview(
        val editor: Long,
        val connection: InputConnection,
        val original: Pair<Int, Int>,
        val before: String,
        val originalText: String,
        var selected: Pair<Int, Int> = original,
        var selectedText: String = originalText
    )
    private var cursor: CursorSession? = null
    private var deletion: DeletePreview? = null
    private var clearPreview: DeletePreview? = null
    private var rejected = false
    val movingCursor get() = cursor != null
    val previewingDeletion get() = deletion != null
    val expectedSelection = AospCursorState()
    var activeDeleteRepeat: Any? = null

    fun beginCursor(epoch: Long, ic: InputConnection): Boolean {
        cursor?.let { return it.connection === ic && it.epoch == epoch }
        cursor = CursorSession(epoch, ic)
        return true
    }

    private fun cursorFor(epoch: Long, ic: InputConnection?) =
        cursor?.takeIf { it.epoch == epoch && it.connection === ic }

    fun moveCursor(epoch: Long, ic: InputConnection, steps: Int, extendSelection: Boolean) {
        if (steps == 0 || cursorFor(epoch, ic) == null) return
        val key = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        ic.beginBatchEdit()
        try {
            EditorOps.sendEditingKey(ic, key, presses = abs(steps), shift = extendSelection)
        } finally {
            ic.endBatchEdit()
        }
    }

    fun finishCursor(epoch: Long, ic: InputConnection?): Boolean {
        cursorFor(epoch, ic) ?: return false
        cursor = null
        return true
    }

    private fun startDeletePreview(epoch: Long, ic: InputConnection): DeletePreview? {
        val original = EditorOps.position(ic) ?: return null
        if (original.first < 0 || original.second < 0) return null
        val selected = ic.getSelectedText(0)?.toString().orEmpty()
        if (original.first != original.second) {
            if (selected.length != kotlin.math.abs(original.second - original.first)) return null
            return DeletePreview(epoch, ic, original, "", selected)
        }
        val before = ic.getTextBeforeCursor(EditorOps.WORD_LOOKBACK, 0)?.toString() ?: return null
        if (before.length > original.first || selected.isNotEmpty()) return null
        return DeletePreview(epoch, ic, original, before, "")
    }

    private fun ownsDeletePreview(preview: DeletePreview, epoch: Long, connection: InputConnection?): Boolean =
        preview.editor == epoch && connection === preview.connection &&
            EditorOps.position(preview.connection) == preview.selected &&
            preview.connection.getSelectedText(0)?.toString().orEmpty() == preview.selectedText

    fun previewDelete(epoch: Long, ic: InputConnection, count: Int, begin: () -> Boolean, started: () -> Unit) {
        if (rejected) return
        val preview = deletion ?: (if (begin()) startDeletePreview(epoch, ic) else null)?.also {
            deletion = it
            started()
        }
        if (preview == null || !ownsDeletePreview(preview, epoch, ic)) {
            rejected = true
            return
        }
        val start = EditorOps.wordDeletionStart(preview.before, count)
        val suffix = preview.before.substring(start)
        val selection = (preview.original.first - suffix.length) to preview.original.second
        if (selection == preview.selected) return
        if (ic.setSelection(selection.first, selection.second)) {
            preview.selected = selection
            preview.selectedText = suffix + preview.originalText
        } else rejected = true
    }

    fun finishDelete(
        epoch: Long,
        ic: InputConnection?,
        commit: Boolean,
        remember: Boolean = false,
        deleted: (KeyboardDeletionSnapshot.Swipe?) -> Unit,
    ): Boolean {
        val preview = deletion
        val canCommit = commit && !rejected
        deletion = null
        rejected = false
        if (preview == null || !ownsDeletePreview(preview, epoch, ic)) return false
        if (canCommit && preview.selectedText.isNotEmpty()) {
            val undo = if (remember) KeyboardDeletionSnapshot.captureSwipe(
                preview.connection, preview.selected, preview.selectedText,
            ) else null
            if (preview.connection.commitText("", 1)) {
                deleted(undo)
                return true
            }
        }
        if (preview.selected != preview.original) {
            preview.connection.setSelection(preview.original.first, preview.original.second)
        }
        return true
    }

    // Keep the position *after* any repeated deletes. A cancelled drag must not
    // alter earlier edits or a selection the app has since changed itself.
    fun previewClear(epoch: Long, ic: InputConnection): Boolean {
        if (clearPreview != null || deletion != null) return false
        val original = EditorOps.position(ic) ?: return false
        if (original.first < 0 || original.second < 0) return false
        if (!ic.performContextMenuAction(android.R.id.selectAll)) return false
        val all = ru.govorun.input.EditorCommands.surrounding(ic, 0, 1)
        if (all == null || all.offset != 0 || all.selectionStart != 0 ||
            all.selectionEnd != all.text.length || all.text.isEmpty()) {
            ic.setSelection(original.first, original.second)
            return false
        }
        clearPreview = DeletePreview(epoch, ic, original, "", "", 0 to all.selectionEnd, all.text.toString())
        return true
    }

    fun finishClear(epoch: Long, ic: InputConnection?, commit: Boolean): Boolean {
        val preview = clearPreview ?: return false
        clearPreview = null
        if (!ownsDeletePreview(preview, epoch, ic)) return false
        if (commit && preview.connection.commitText("", 1)) return true
        val restored = preview.connection.setSelection(preview.original.first, preview.original.second)
        return !commit && restored && preview.original.first == preview.original.second
    }

    fun endField(epoch: Long, connection: InputConnection?) {
        finishClear(epoch, connection, commit = false)
        activeDeleteRepeat = null
        cursor = null
        finishDelete(epoch, connection, commit = false) {}
        expectedSelection.reset()
    }

}
