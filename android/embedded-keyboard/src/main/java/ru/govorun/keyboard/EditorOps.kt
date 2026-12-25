// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard
import android.icu.text.BreakIterator
import android.icu.text.UnicodeSet
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.*
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.editor.RussianAbbreviations
import java.util.Locale

internal fun EditorInfo?.expectsRawKeys(): Boolean =
    this != null && inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL

object EditorOps {
    private fun selectionSnapshot(ic: InputConnection) = EditorCommands.surrounding(ic, 1024, 0)
    private fun SurroundingText.position() = (offset + selectionStart) to (offset + selectionEnd)

    fun position(ic: InputConnection): Pair<Int, Int>? = selectionSnapshot(ic)?.position()

    internal data class SwipeStart(val selection: Pair<Int, Int>?, val context: String = "")

    internal fun swipeStart(ic: InputConnection, readContext: Boolean): SwipeStart {
        val snapshot = selectionSnapshot(ic) ?: return SwipeStart(null)
        val selection = snapshot.position()
        if (!readContext || snapshot.selectionStart != snapshot.selectionEnd) return SwipeStart(selection)

        val end = snapshot.selectionStart
        val context = if (end >= SWIPE_CONTEXT_LOOKBACK || snapshot.offset == 0) {
            snapshot.text.subSequence((end - SWIPE_CONTEXT_LOOKBACK).coerceAtLeast(0), end)
        } else {
            // Some editors provide the position and only part of the requested text.
            ic.getTextBeforeCursor(SWIPE_CONTEXT_LOOKBACK, 0) ?: ""
        }
        return SwipeStart(selection, context.toString())
    }

    internal const val SWIPE_CONTEXT_LOOKBACK = 64
    private const val SWIPE_LOOKBACK = 32
    data class SwipePrefix(val text: String = "", val sentenceStart: Boolean = false)

    private fun swipePrefix(before: CharSequence, inputType: Int, russian: Boolean): SwipePrefix {
        val last = before.lastOrNull() ?: return SwipePrefix()
        if (last.isLetterOrDigit() || last in ")]»") return SwipePrefix(" ")
        if (last !in ",." || (inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return SwipePrefix()
        when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_FILTER -> return SwipePrefix()
        }
        val sentenceStart = if (last == '.' && !(russian && RussianAbbreviations.keepsLowercase(before))) {
            val spaced = "$before "
            TextUtils.getCapsMode(spaced, spaced.length, TextUtils.CAP_MODE_SENTENCES) != 0
        } else false
        return SwipePrefix(" ", sentenceStart)
    }
    fun swipeCommitPrefix(ic: InputConnection, expected: Pair<Int, Int>?, inputType: Int, russian: Boolean): SwipePrefix? {
        if (Build.VERSION.SDK_INT >= 31 && expected != null && expected.first == expected.second) {
            val surrounding = ic.getSurroundingText(SWIPE_LOOKBACK, 0, 0)
            if (surrounding != null && surrounding.offset >= 0 &&
                surrounding.selectionStart in 0..surrounding.text.length &&
                surrounding.selectionEnd in 0..surrounding.text.length) {
                val start = surrounding.offset + surrounding.selectionStart
                val end = surrounding.offset + surrounding.selectionEnd
                if (start != expected.first || end != expected.second) return null
                if (surrounding.selectionStart > 0 || start == 0) {
                    return swipePrefix(surrounding.text.subSequence(0, surrounding.selectionStart), inputType, russian)
                }
            }
        }
        if (position(ic) != expected) return null
        if (!ic.getSelectedText(0).isNullOrEmpty()) return SwipePrefix()
        return swipePrefix(ic.getTextBeforeCursor(SWIPE_LOOKBACK, 0) ?: "", inputType, russian)
    }
    fun previousGrapheme(text: String): Int {
        if (text.isEmpty()) return 0
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT); iterator.setText(text)
        return iterator.preceding(text.length).coerceAtLeast(0)
    }
    fun delete(
        ic: InputConnection, byWord: Boolean = false, editorInfo: EditorInfo? = null, repeating: Boolean = false,
    ): Boolean {
        if (editorInfo.expectsRawKeys()) return sendEditingKey(ic, KeyEvent.KEYCODE_DEL)
        val snapshot = ru.govorun.input.EditorCommands.surrounding(ic, WORD_LOOKBACK, 0)
        val hasSelection = snapshot?.let { it.selectionStart != it.selectionEnd }
            ?: !ic.getSelectedText(0).isNullOrEmpty()
        if (hasSelection) return ic.finishComposingText() && ic.commitText("", 1)
        if (snapshot == null) {
            // A missing selection read does not prove that the cursor is collapsed.
            // Let the editor handle Backspace instead of deleting outside a possible selection.
            if (repeating && ic.getTextBeforeCursor(1, 0)?.isEmpty() == true) return false
            return sendEditingKey(ic, KeyEvent.KEYCODE_DEL)
        }
        val end = snapshot.selectionStart
        val before = snapshot.text.subSequence((end - WORD_LOOKBACK).coerceAtLeast(0), end).toString()
        // A text field can forward keys to a separate editor while exposing an empty local buffer.
        if (before.isEmpty()) return !repeating && sendEditingKey(ic, KeyEvent.KEYCODE_DEL)
        val start = if (byWord) wordDeletionStart(before, 1) else previousGrapheme(before)
        if (start == 0 && before.length == WORD_LOOKBACK) return false // Do not split a truncated cluster.
        return start < before.length && ic.deleteSurroundingText(before.length - start, 0)
    }

    // A busy editor may still accept a key even when it cannot share its text.
    internal fun sendEditingKey(ic: InputConnection, keyCode: Int, presses: Int = 1, shift: Boolean = false): Boolean {
        val now = SystemClock.uptimeMillis()
        fun event(action: Int, code: Int, metaState: Int) = KeyEvent(now, now, action, code, 0, metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE)
        val modifiers = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        val down = event(KeyEvent.ACTION_DOWN, keyCode, modifiers)
        // Android text fields track Shift presses separately from the arrow's modifier mask.
        if (shift && !ic.sendKeyEvent(event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, modifiers))) return false
        try {
            if (!ic.sendKeyEvent(down)) return false
            for (repeat in 1 until presses) {
                if (!ic.sendKeyEvent(KeyEvent.changeTimeRepeat(down, now, repeat))) break
            }
            return ic.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
        } finally {
            if (shift) ic.sendKeyEvent(event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0))
        }
    }
    internal const val WORD_LOOKBACK = 4096
    private val deletionPunctuation = UnicodeSet("[:P:]").freeze()

    fun wordDeletionStart(before: String, count: Int): Int {
        if (count <= 0 || before.isEmpty()) return before.length
        val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(before) }
        var start = before.length
        repeat(count) {
            while (start > 0 && before[start - 1].isWhitespace()) start--
            // Trailing punctuation accompanies its word. A sign to the left
            // of the word starts the next step, even with no separating space.
            while (start > 0) {
                val point = before.codePointBefore(start)
                if (!deletionPunctuation.contains(point)) break
                start -= Character.charCount(point)
            }
            if (start > 0 && !before[start - 1].isWhitespace()) {
                val wordStart = words.preceding(start).coerceAtLeast(0)
                start = deletionBoundary(before, wordStart, start)
            }
        }
        return if (start == 0 && before.length == WORD_LOOKBACK) before.length else start
    }

    private fun deletionBoundary(text: String, start: Int, end: Int): Int {
        var right = end
        while (right > start) {
            val point = text.codePointBefore(right)
            val left = right - Character.charCount(point)
            // ICU can keep "word.word" in one segment. Keep apostrophes and
            // decimal separators inside a token, and split other punctuation.
            if (deletionPunctuation.contains(point) && point != 39 && point != 0x2019) {
                val decimal = (point == '.'.code || point == ','.code) && left > start && right < end &&
                    Character.isDigit(text.codePointBefore(left)) && Character.isDigit(text.codePointAt(right))
                if (!decimal) return right
            }
            right = left
        }
        return start
    }
}
