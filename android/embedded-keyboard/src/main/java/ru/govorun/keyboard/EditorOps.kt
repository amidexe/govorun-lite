// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard
import android.icu.text.BreakIterator
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.*
import java.util.Locale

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
    fun delete(ic: InputConnection, byWord: Boolean = false): Boolean {
        if (!ic.getSelectedText(0).isNullOrEmpty()) return ic.commitText("", 1)
        val before = ic.getTextBeforeCursor(WORD_LOOKBACK, 0)?.toString() ?: return sendBackspace(ic)
        if (before.isEmpty()) return false
        val start = if (byWord) wordDeletionStart(before, 1) else previousGrapheme(before)
        if (start == 0 && before.length == WORD_LOOKBACK) return false // Do not split a truncated cluster.
        return start < before.length && ic.deleteSurroundingText(before.length - start, 0)
    }

    // A busy editor may still accept a key even when it cannot share its text.
    private fun sendBackspace(ic: InputConnection): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE)
        if (!ic.sendKeyEvent(down)) return false
        return ic.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
    }
    internal const val WORD_LOOKBACK = 4096
    fun wordDeletionStart(before: String, count: Int): Int {
        var start = before.length
        repeat(count) {
            while (start > 0 && before[start - 1].isWhitespace()) start--
            while (start > 0 && !before[start - 1].isWhitespace()) start--
        }
        return if (start == 0 && before.length == WORD_LOOKBACK) before.length else start
    }
    data class CursorMove(val anchor: Pair<Int, Int>, val to: Pair<Int, Int>)
    fun move(ic: InputConnection, steps: Int, expected: Pair<Int, Int>?): CursorMove? {
        val e = ru.govorun.input.EditorCommands.surrounding(ic, 4096, 4096) ?: return null
        val text = e.text.toString()
        val from = (e.selectionStart + e.offset) to (e.selectionEnd + e.offset)
        if (expected != null && expected != from) return null
        val start = minOf(e.selectionStart, e.selectionEnd)
        val end = maxOf(e.selectionStart, e.selectionEnd)
        if (start < 0 || end > text.length) return null
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT); iterator.setText(text)
        val middle = start + (end - start) / 2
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
