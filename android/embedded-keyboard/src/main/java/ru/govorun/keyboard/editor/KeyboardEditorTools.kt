// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.ui.MAX_TEMPLATE_ALIAS
import ru.govorun.keyboard.ui.isTemplateAliasCharacter
import ru.govorun.keyboard.EditorOps

internal data class KeyboardLocalAction(
    val label: String,
    val preview: String = label,
    val restoreCaret: Int? = null,
    val restoreField: EditorTarget? = null,
    val expiresAt: Long = 0L,
    val isCurrent: () -> Boolean = { true },
    val run: () -> Unit,
) {
    val restore get() = restoreCaret != null
}

internal data class KeyboardAliasRange(val value: String, val start: Int, val end: Int)

internal fun readKeyboardAlias(connection: InputConnection): KeyboardAliasRange? = runCatching {
    val data = EditorCommands.surrounding(connection, MAX_TEMPLATE_ALIAS + 1, 1) ?: return null
    val cursor = data.selectionStart
    if (cursor != data.selectionEnd || cursor == 0 ||
        data.text.getOrNull(cursor)?.isTemplateAliasCharacter() == true) return null
    val word = data.text.subSequence((cursor - MAX_TEMPLATE_ALIAS - 1).coerceAtLeast(0), cursor)
        .takeLastWhile(Char::isTemplateAliasCharacter).toString()
    if (word.isEmpty() || word.length > MAX_TEMPLATE_ALIAS || word.length == cursor && data.offset != 0) return null
    KeyboardAliasRange(word, data.offset + cursor - word.length, data.offset + cursor)
}.getOrNull()

internal object KeyboardDeletionSnapshot {
    private const val LIMIT = 16_000

    data class Swipe(val caret: Int, val removed: String, val remaining: String) {
        fun restores(text: String): Boolean =
            text.length == remaining.length + removed.length &&
                text.regionMatches(0, remaining, 0, caret) &&
                text.regionMatches(caret, removed, 0, removed.length) &&
                text.regionMatches(caret + removed.length, remaining, caret, remaining.length - caret)

        fun matches(connection: InputConnection): Boolean = runCatching {
            if (EditorOps.position(connection) != (caret to caret)) return false
            if (remaining.isEmpty()) KeyboardDeletionSnapshot.empty(connection)
            else KeyboardDeletionSnapshot.capture(connection) == remaining
        }.getOrDefault(false)
    }

    fun captureFollowing(connection: InputConnection, previous: Swipe): Swipe? = runCatching {
        val (start, end) = EditorOps.position(connection) ?: return null
        if (start != end || start !in 0 until previous.caret) return null
        val removed = previous.remaining.substring(start, previous.caret)
        val remaining = previous.remaining.removeRange(start, previous.caret)
        Swipe(start, removed, remaining).takeIf { it.matches(connection) }
    }.getOrNull()

    fun captureSwipe(connection: InputConnection, selection: Pair<Int, Int>, removed: String): Swipe? {
        val text = capture(connection) ?: return null
        val start = minOf(selection.first, selection.second)
        val end = maxOf(selection.first, selection.second)
        if (start < 0 || end > text.length || text.substring(start, end) != removed) return null
        return Swipe(start, removed, text.removeRange(start, end))
    }

    fun capture(connection: InputConnection): String? = runCatching {
        val flags = InputConnection.GET_TEXT_WITH_STYLES
        val data = connection.getSurroundingText(LIMIT + 1, LIMIT + 1, flags)
        val text = if (data != null && data.offset >= 0) {
            if (data.offset != 0) return null
            data.text
        } else {
            val request = ExtractedTextRequest().apply { hintMaxChars = LIMIT + 1; this.flags = flags }
            val extracted = connection.getExtractedText(request, 0) ?: return null
            if (extracted.startOffset != 0 || extracted.partialStartOffset >= 0) return null
            extracted.text ?: return null
        }
        plainText(text)
    }.getOrNull()

    fun captureSelection(connection: InputConnection, hasSelection: Boolean): String? = runCatching {
        val flags = InputConnection.GET_TEXT_WITH_STYLES
        val selected = connection.getSelectedText(flags)
        if (!selected.isNullOrEmpty()) return plainText(selected)
        // Some hosts only expose the selection through surrounding/extracted text.
        // Do not add a second round trip to ordinary Backspace.
        if (!hasSelection) return null
        val live = EditorCommands.surrounding(connection, 1, 1, flags) ?: return null
        if (live.offset != 0 || minOf(live.selectionStart, live.selectionEnd) != 0 ||
            maxOf(live.selectionStart, live.selectionEnd) != live.text.length) return null
        plainText(live.text)
    }.getOrNull()

    private fun plainText(text: CharSequence): String? =
        text.takeIf { it.length in 1..LIMIT && EditorCommands.formatting(it).isEmpty() }?.toString()

    fun empty(connection: InputConnection): Boolean = runCatching {
        val data = EditorCommands.surrounding(connection, 1, 1) ?: return false
        data.offset == 0 && data.text.isEmpty()
    }.getOrDefault(false)
}
