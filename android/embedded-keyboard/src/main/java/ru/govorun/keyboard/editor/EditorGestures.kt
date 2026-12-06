// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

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
        val first = 46 * density
        val step = 40 * density
        val next = if (left < first) 0 else (1 + ((left - first) / step).toInt()).coerceAtMost(16)
        // Keep the current fragment selected through a small reversal around its boundary.
        val stable = if (previous != null && previous > next &&
            left >= first + (previous - 1) * step - 4 * density) previous else next
        count = stable
        return stable
    }

    fun reset() { count = null }
}

/** Selections and repeat actions belong to the field in which the gesture began. */
internal class EditorGestures {
    private data class CursorDrag(val editor: Long, val connection: InputConnection,
                                  val original: Pair<Int, Int>, var selected: Pair<Int, Int>)
    private data class DeletePreview(
        val editor: Long,
        val connection: InputConnection,
        val original: Pair<Int, Int>,
        val before: String,
        val originalText: String,
        var selected: Pair<Int, Int> = original,
        var selectedText: String = originalText
    )
    private var cursor: CursorDrag? = null
    private var deletion: DeletePreview? = null
    private var rejected = false
    val movingCursor get() = cursor != null
    val expectedSelection = AospCursorState()
    var spaceDragSelection: Pair<Int, Int>? = null
    var activeDeleteRepeat: Any? = null

    fun moveCursor(epoch: Long, ic: InputConnection, steps: Int): Boolean {
        val active = cursor
        if (active != null && (active.connection !== ic || active.editor != epoch)) return false
        val move = EditorOps.move(ic, steps, active?.selected, active?.original?.first) ?: return false
        if (active == null) cursor = CursorDrag(epoch, ic, move.anchor, move.to) else active.selected = move.to
        return true
    }

    fun finishCursor(epoch: Long, ic: InputConnection?, cancel: Boolean): Boolean {
        val drag = cursor ?: return true
        cursor = null
        if (drag.editor != epoch || drag.connection !== ic) return false
        if (cancel && (EditorOps.position(ic) != drag.selected ||
                (drag.selected != drag.original && !ic.setSelection(drag.original.first, drag.original.second)))) return false
        spaceDragSelection = if (cancel) drag.original else drag.selected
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

    fun finishDelete(epoch: Long, ic: InputConnection?, commit: Boolean, deleted: () -> Unit): Boolean {
        val preview = deletion
        val canCommit = commit && !rejected
        deletion = null
        rejected = false
        if (preview == null || !ownsDeletePreview(preview, epoch, ic)) return false
        if (canCommit && preview.selectedText.isNotEmpty() && preview.connection.commitText("", 1)) {
            deleted()
        } else if (preview.selected != preview.original) {
            preview.connection.setSelection(preview.original.first, preview.original.second)
        }
        return true
    }

    fun endField(epoch: Long, connection: InputConnection?) {
        activeDeleteRepeat = null
        finishCursor(epoch, connection, cancel = true)
        finishDelete(epoch, connection, commit = false) {}
        spaceDragSelection = null
        expectedSelection.reset()
    }
}
