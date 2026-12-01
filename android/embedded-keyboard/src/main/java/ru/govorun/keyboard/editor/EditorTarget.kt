// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands

/** A remote editor can reuse a connection or a field ID after restarting input. */
internal class EditorTarget(val epoch: Long, val connection: InputConnection, private val info: EditorInfo) {
    fun matches(epoch: Long, connection: InputConnection?, info: EditorInfo?) =
        this.epoch == epoch && this.connection === connection && this.info === info
}

internal fun editorSelection(connection: InputConnection): Pair<Int, Int>? = try {
    EditorCommands.surrounding(connection, 0, 0)?.let { (it.offset + it.selectionStart) to (it.offset + it.selectionEnd) }
} catch (_: RuntimeException) {
    // The host can close a remote editor while the IME is reading its selection.
    null
}
