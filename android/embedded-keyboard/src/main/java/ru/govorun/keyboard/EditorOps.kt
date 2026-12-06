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
import java.util.Locale

internal fun EditorInfo?.expectsRawKeys(): Boolean =
    this != null && inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL

object EditorOps {
    fun position(ic: InputConnection): Pair<Int, Int>? = ru.govorun.input.EditorCommands.surrounding(ic, 1024, 0)
        ?.let { (it.offset + it.selectionStart) to (it.offset + it.selectionEnd) }
    private const val SWIPE_LOOKBACK = 32
    data class SwipePrefix(val text: String = "", val sentenceStart: Boolean = false)

    private fun swipePrefix(before: CharSequence, inputType: Int): SwipePrefix {
        val last = before.lastOrNull() ?: return SwipePrefix()
        if (last.isLetterOrDigit() || last in ")]»") return SwipePrefix(" ")
        if (last !in ",." || (inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return SwipePrefix()
        when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_FILTER -> return SwipePrefix()
        }
        val sentenceStart = if (last == '.') {
            val spaced = "$before "
            TextUtils.getCapsMode(spaced, spaced.length, TextUtils.CAP_MODE_SENTENCES) != 0
        } else false
        return SwipePrefix(" ", sentenceStart)
    }
    fun swipeCommitPrefix(ic: InputConnection, expected: Pair<Int, Int>?, inputType: Int): SwipePrefix? {
        if (Build.VERSION.SDK_INT >= 31 && expected != null && expected.first == expected.second) {
            val surrounding = ic.getSurroundingText(SWIPE_LOOKBACK, 0, 0)
            if (surrounding != null && surrounding.offset >= 0 &&
                surrounding.selectionStart in 0..surrounding.text.length &&
                surrounding.selectionEnd in 0..surrounding.text.length) {
                val start = surrounding.offset + surrounding.selectionStart
                val end = surrounding.offset + surrounding.selectionEnd
                if (start != expected.first || end != expected.second) return null
                if (surrounding.selectionStart > 0 || start == 0) {
                    return swipePrefix(surrounding.text.subSequence(0, surrounding.selectionStart), inputType)
                }
            }
        }
        if (position(ic) != expected) return null
        if (!ic.getSelectedText(0).isNullOrEmpty()) return SwipePrefix()
        return swipePrefix(ic.getTextBeforeCursor(SWIPE_LOOKBACK, 0) ?: "", inputType)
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
        if (!ic.getSelectedText(0).isNullOrEmpty()) return ic.commitText("", 1)
        val before = ic.getTextBeforeCursor(WORD_LOOKBACK, 0)?.toString() ?: return sendEditingKey(ic, KeyEvent.KEYCODE_DEL)
        // A text field can forward keys to a separate editor while exposing an empty local buffer.
        if (before.isEmpty()) return !repeating && sendEditingKey(ic, KeyEvent.KEYCODE_DEL)
        val start = if (byWord) wordDeletionStart(before, 1) else previousGrapheme(before)
        if (start == 0 && before.length == WORD_LOOKBACK) return false // Do not split a truncated cluster.
        return start < before.length && ic.deleteSurroundingText(before.length - start, 0)
    }

    // A busy editor may still accept a key even when it cannot share its text.
    internal fun sendEditingKey(ic: InputConnection, keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE)
        if (!ic.sendKeyEvent(down)) return false
        return ic.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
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

    data class CursorMove(val anchor: Pair<Int, Int>, val to: Pair<Int, Int>)
    fun move(ic: InputConnection, steps: Int, expected: Pair<Int, Int>?, origin: Int? = null): CursorMove? {
        val e = ru.govorun.input.EditorCommands.surrounding(ic, 4096, 4096) ?: return null
        val text = e.text.toString()
        val from = (e.selectionStart + e.offset) to (e.selectionEnd + e.offset)
        if (expected != null && expected != from) return null
        val start = minOf(e.selectionStart, e.selectionEnd)
        val end = maxOf(e.selectionStart, e.selectionEnd)
        if (start < 0 || end > text.length) return null
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT); iterator.setText(text)
        val middle = origin?.minus(e.offset) ?: (start + (end - start) / 2)
        if (middle !in 0..text.length) return null
        var pos = if (iterator.isBoundary(middle)) middle else iterator.preceding(middle)
        val anchor = pos + e.offset
        repeat(kotlin.math.abs(steps).coerceAtMost(64)) {
            val next = if (steps < 0) iterator.preceding(pos) else iterator.following(pos)
            if (next != BreakIterator.DONE) pos = next
        }
        val absolute = pos + e.offset
        val to = absolute to absolute
        return if (to == from || ic.setSelection(absolute, absolute)) CursorMove(anchor to anchor, to) else null
    }
}
