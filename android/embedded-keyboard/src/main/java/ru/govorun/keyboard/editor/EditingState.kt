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

    fun forgetInput() {
        typedCaret = null
        typedCharacters = 0
    }

    fun clearTypingOffer(): Boolean {
        val wasShown = paragraphCaret != null
        paragraphCaret = null
        forgetInput()
        return wasShown
    }

    fun observeSelection(start: Int, end: Int, deferCaretChange: Boolean = false, liveRange: () -> Pair<Int, Int>?): Boolean {
        val next = if (start >= 0 && end >= 0 && start != end) start to end else null
        if (next != null && typedCaret != null) {
            val live = liveRange()
            if (live != null && live != next && live != (end to start)) return false
        }
        val changed = selection != next
        selection = next
        if (next != null) clearTypingOffer()
        else if (!deferCaretChange && paragraphCaret != null && start != paragraphCaret) return showParagraph(null)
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
        typedCharacters = (typedCharacters + delta).coerceAtLeast(0)
        typedCaret = caret.takeIf { hasManualInput }
        // Keep the offer anchored through our own edits. The idle snapshot rechecks the
        // trimmed paragraph length, including after corrections, completions and deletes.
        return paragraphCaret != null && showParagraph(caret?.takeIf { it > 0 })
    }

    fun showParagraph(caret: Int?): Boolean {
        val visibilityChanged = (paragraphCaret == null) != (caret == null)
        paragraphCaret = caret
        return visibilityChanged
    }
}
