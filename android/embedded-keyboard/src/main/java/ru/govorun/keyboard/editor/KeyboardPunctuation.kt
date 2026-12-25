// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.text.TextUtils
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.isKeyboardLookup
import ru.govorun.keyboard.ui.KeyboardPreferences

internal data class KeyboardPunctuationEdit(
    val snapshot: SurroundingText,
    val start: Int,
    val caret: Int,
    val text: String,
    val next: Int,
    val spaceBeforeNextLetter: Boolean,
) {
    fun commit(connection: InputConnection): Boolean = if (start == caret && next == caret + text.length) {
        connection.commitText(text, 1)
    } else EditorCommands.replaceRange(connection, start, caret, text, caret, caret, next, next)
}

// Inspect the whole prefix for address and abbreviation checks, but move only the last space.
internal fun punctuationWordEnd(field: CharSequence, caret: Int): Int? {
    var end = caret
    while (end > 0 && (field[end - 1] == ' ' || field[end - 1] == '\u00a0')) end--
    val left = field.getOrNull(end - 1) ?: return null
    return end.takeIf { left.isLetterOrDigit() || left in ".,!?»”)]" }
}

internal fun punctuationStart(wordEnd: Int, caret: Int) = maxOf(wordEnd, caret - 1)

internal fun KeyboardService.punctuationEdit(value: String, connection: InputConnection): KeyboardPunctuationEdit? {
    val sign = value.singleOrNull() ?: return null
    if (sign !in ".,!?" || password || surface.compact || surface.numeric ||
        !KeyboardPreferences.punctuationSpaces(Appearance.prefs(this))) return null
    val editor = currentInputEditorInfo ?: return null
    if (isKeyboardLookup(editor) || KeyboardTextContext.isAddressField(editor.inputType) ||
        !KeyboardTextContext.allowsTypedCorrection(editor.inputType)) return null
    val snapshot = EditorCommands.surrounding(connection, 128, 2) ?: return null
    val caret = snapshot.selectionEnd
    if (snapshot.selectionStart != caret) return null

    val field = snapshot.text
    val before = punctuationWordEnd(field, caret) ?: return null
    val left = field[before - 1]
    val token = field.subSequence(0, before).takeLastWhile { !it.isWhitespace() }
    if (token.any { it in "@/\\" }) return null

    val right = field.getOrNull(caret)
    val abbreviatedPrefix = sign == '.' && left.isLowerCase() && field.getOrNull(before - 2)?.isLetter() != true &&
        field.subSequence(0, before - 1).lastOrNull { !it.isWhitespace() }?.isDigit() != true &&
        !(surface.russian && RussianAbbreviations.endsAbbreviation(field.subSequence(0, before).toString() + sign))
    val start = snapshot.offset + punctuationStart(before, caret)
    val separate = right == null && (!abbreviatedPrefix || before < caret)
    val text = if (separate && before < caret) "$value " else value
    val next = start + text.length + if (right == ' ') 1 else 0
    return KeyboardPunctuationEdit(snapshot, start, snapshot.offset + caret, text, next,
        spaceBeforeNextLetter = separate)
}

internal fun KeyboardService.pendingPunctuationContext(connection: InputConnection): String? {
    val tap = spaceTap ?: return null
    val sign = tap.punctuation ?: return null
    val snapshot = EditorCommands.surrounding(connection, RussianAbbreviations.LOOKBACK, 1) ?: return null
    val caret = snapshot.selectionStart
    if (snapshot.selectionEnd != caret || snapshot.offset + caret != tap.end ||
        snapshot.text.getOrNull(caret - 1) != sign || caret != snapshot.text.length) return null
    return snapshot.text.subSequence(0, caret).toString()
}

internal fun KeyboardService.pendingPunctuationCaps(connection: InputConnection, modes: Int): Int {
    val before = pendingPunctuationContext(connection) ?: return 0
    val withSpace = "$before "
    return TextUtils.getCapsMode(withSpace, withSpace.length, modes)
}
