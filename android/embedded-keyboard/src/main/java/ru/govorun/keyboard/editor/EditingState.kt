// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

/** Selection and edit offers for one field. Offsets are supplied by its InputConnection. */
internal class EditingState {
    var selection: Pair<Int, Int>? = null
        private set
    var typedCaret: Int? = null
        private set
    var paragraphCaret: Int? = null
        private set
    private var typedCharacters = 0
    val hasManualInput get() = typedCharacters > 0

    fun reset() {
        selection = null
        clearTypingOffer()
    }

    fun clearTypingOffer(): Boolean {
        val wasShown = paragraphCaret != null
        paragraphCaret = null
        typedCaret = null
        typedCharacters = 0
        return wasShown
    }

    fun observeSelection(start: Int, end: Int, liveRange: () -> Pair<Int, Int>?): Boolean {
        val next = if (start >= 0 && end >= 0 && start != end) start to end else null
        if (next != null && typedCaret != null) {
            val live = liveRange()
            if (live != null && live != next && live != (end to start)) return false
        }
        val changed = selection != next
        selection = next
        if (next != null) clearTypingOffer()
        return changed
    }

    fun noteKey(value: String, available: Boolean, readCaret: () -> Int?): Boolean {
        selection = null
        if (value == "↵" || '\n' in value || '\r' in value || !available) return clearTypingOffer()
        val delta = when (value) {
            "⌫" -> -1
            "Пробел" -> if (hasManualInput) 1 else 0
            else -> value.codePointCount(0, value.length)
        }
        return recordTypedEdit(delta, readCaret())
    }

    fun recordTypedEdit(delta: Int, caret: Int?): Boolean {
        if (caret == null) return clearTypingOffer()
        typedCharacters = (typedCharacters + delta).coerceAtLeast(0)
        typedCaret = caret.takeIf { hasManualInput }
        return false
    }

    fun showParagraph(caret: Int?): Boolean {
        if (paragraphCaret == caret) return false
        paragraphCaret = caret
        return true
    }
}
