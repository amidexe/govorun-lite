// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.os.Build
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands

/** A remote editor can reuse a connection or a field ID after restarting input. */
internal class EditorTarget(val epoch: Long, val connection: InputConnection, private val info: EditorInfo) {
    /** Field IDs can be reused by views. Only a system-identified restart is eligible. */
    fun sameViewAs(other: EditorTarget): Boolean {
        if (Build.VERSION.SDK_INT < 36 || info.packageName.isNullOrEmpty()) return false
        val id = info.autofillId ?: return false
        return id == other.info.autofillId && info.packageName == other.info.packageName &&
            info.fieldId == other.info.fieldId && info.fieldName == other.info.fieldName &&
            info.inputType == other.info.inputType && info.imeOptions == other.info.imeOptions
    }

    fun matches(epoch: Long, connection: InputConnection?, info: EditorInfo?) =
        this.epoch == epoch && this.connection === connection && this.info === info
}

internal fun editorSelection(connection: InputConnection): Pair<Int, Int>? =
    editorSnapshot(connection, 0, 0)?.let { (it.offset + it.selectionStart) to (it.offset + it.selectionEnd) }

internal fun editorSnapshot(connection: InputConnection, before: Int, after: Int) = try {
    EditorCommands.surrounding(connection, before, after)
} catch (_: RuntimeException) {
    // The host can close a remote editor while the IME is reading its selection.
    null
}
