// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

internal enum class HeaderContent { TOOLS, EDIT, RESTORE, PASTE, INPUT }

/** One owner for the space between the menu and the microphone. */
internal fun headerContent(
    manual: Boolean, tools: Boolean, reserved: Boolean, words: Boolean,
    restore: Boolean, editHistory: Boolean, working: Boolean, toolBusy: Boolean,
    improve: Boolean, paste: Boolean,
): HeaderContent = when {
    manual -> HeaderContent.TOOLS
    reserved -> HeaderContent.INPUT
    restore -> HeaderContent.RESTORE
    editHistory -> HeaderContent.EDIT
    working -> if (tools && toolBusy) HeaderContent.TOOLS else HeaderContent.EDIT
    // Typing consumes the pending copy. Moving the caret and delayed results do not.
    paste -> HeaderContent.PASTE
    words -> HeaderContent.INPUT
    improve -> HeaderContent.EDIT
    tools -> HeaderContent.TOOLS
    else -> HeaderContent.INPUT
}

/** Menu intent only. The clipboard owns its own lifetime. */
internal enum class KeyboardCommandMode {
    Editing, Manual, Dismissed, Opening;

    fun toggle(shown: Boolean) = if (shown) Dismissed else Manual

    // Select all → Copy/Cut stays in the same menu until the caret moves.
    fun moveTo(selection: Boolean) = if (this == Manual && !selection) Editing else this

    fun showTools(automatic: Boolean, pending: Boolean, shown: Boolean) = when (this) {
        Manual -> true
        Dismissed, Opening -> false
        Editing -> automatic && (!pending || shown)
    }
}

/** The editor can acknowledge consecutive DPAD events together or one at a time.
 * An arrow at a boundary may have no callback. Expire that request, never the menu. */
internal class ToolbarCaretMoves {
    private var pending = 0
    private var until = 0L

    fun reset() { pending = 0 }

    // At a boundary, repeats may have produced no callbacks. Only the last step
    // can still be in flight on release. Do not absorb a subsequent tap in the text.
    fun finishRepeat() { pending = pending.coerceAtMost(1) }

    fun request(now: Long) {
        if (now > until) reset()
        pending++
        until = now + 500L
    }

    inline fun acknowledge(
        now: Long, oldStart: Int, oldEnd: Int, start: Int, end: Int,
        singleGlyph: (Int) -> Boolean = { false },
    ): Boolean {
        if (pending == 0) return false
        if (now > until || start < 0 || start != end) {
            reset()
            return false
        }
        // An unrelated tap can arrive after an arrow at the edge had no effect.
        // A single emoji or the collapse of a selection can also span several units.
        val distance = if (oldStart == oldEnd) kotlin.math.abs(start - oldStart) else 1
        if (distance > pending && !singleGlyph(distance)) {
            reset()
            return false
        }
        pending = (pending - distance.coerceAtLeast(1)).coerceAtLeast(0)
        return true
    }
}
