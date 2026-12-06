// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.ui.MAX_TEMPLATE_ALIAS
import ru.govorun.keyboard.ui.isTemplateAliasCharacter

internal data class KeyboardLocalAction(
    val label: String,
    val restore: Boolean = false,
    val preview: String = label,
    val run: () -> Unit,
)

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

    fun captureSelection(connection: InputConnection): String? = runCatching {
        connection.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES)?.let(::plainText)
    }.getOrNull()

    private fun plainText(text: CharSequence): String? =
        text.takeIf { it.length in 1..LIMIT && EditorCommands.formatting(it).isEmpty() }?.toString()

    fun empty(connection: InputConnection): Boolean = runCatching {
        val data = EditorCommands.surrounding(connection, 1, 1) ?: return false
        data.offset == 0 && data.text.isEmpty()
    }.getOrDefault(false)
}
