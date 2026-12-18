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
