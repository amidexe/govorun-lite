// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.editor.EditorTarget
import ru.govorun.keyboard.ui.isKeyboardPasswordInput

internal const val MAX_KEYBOARD_PARAGRAPH_EDIT = 1_000

fun isKeyboardToolTextField(info: EditorInfo?): Boolean {
    val type = info?.inputType ?: return false
    val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
    if (info.packageName.isNullOrBlank() || isKeyboardPasswordInput(type) ||
        info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 ||
        action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO ||
        type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
    return when (type and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_FILTER -> false
        else -> true
    }
}

/** One guarded edit, with reversible local versions. The server never receives surrounding text. */
class KeyboardTextImprovement(
    private val maximumCharacters: Int,
    private val connection: () -> InputConnection?,
    private val editor: () -> EditorInfo?,
    private val request: (String, EditorInfo, String?, (TextImprovementResult) -> Boolean) -> (() -> Unit)?,
    private val onStateChanged: () -> Unit,
    private val onApplied: () -> Unit,
    private val onTooShort: (Int) -> Unit,
    private val feedback: (Int) -> Unit,
    private val fieldEpoch: () -> Long = { 0L },
) {
    private data class Insertion(val ic: InputConnection, val info: EditorInfo, val target: Target)
    private var insertion: Insertion? = null

    fun clearInsertion() { insertion = null }

    fun insertionCaret(minimum: Int): Int? {
        val confirmed = insertion ?: return null
        return confirmed.target.end.takeIf { confirmed.ic === connection() && confirmed.info === editor() &&
            !confirmed.target.belowMinimum(minimum) }
    }

    fun confirmInsertion(text: String, original: String? = null, append: Boolean = false) {
        val ic = connection() ?: return
        val info = editor()?.takeIf(::isKeyboardToolTextField) ?: return
        val current = snapshot(ic) ?: return
        val end = current.selection.first
        val start = end - text.length
        if (text.isBlank() || current.hasSelection || start < current.offset ||
            !current.text.regionMatches(start - current.offset, text, 0, text.length)) {
            clearInsertion()
            return
        }
        val prior = insertion?.takeIf { append && it.ic === ic && it.info === info &&
            it.target.end == start && current.contains(it.target) }
        val value = prior?.let { it.target.text + text } ?: text
        val target = Target(end - value.length, value)
        insertion = null
        if (target.trimmed.codePointCount(0, target.trimmed.length) > maximumCharacters ||
            current.formatted(target.start, target.end)) return
        insertion = Insertion(ic, info, target)
        if (original != null && original != text) {
            val local = start - current.offset
            val undo = start + original.length
            edit = Edit(ic, info, Target(start, original), text, undo to undo, end to end,
                current.text.substring((local - ANCHOR).coerceAtLeast(0), local),
                current.text.substring(current.end, (current.end + ANCHOR).coerceAtMost(current.text.length)))
        }
    }

    private fun target(current: Snapshot): Target? {
        val voice = insertion?.takeIf { !current.hasSelection && it.ic === connection() && it.info === editor() &&
            it.target.end == current.selection.second && current.contains(it.target) }
        return voice?.target ?: current.target(maximumFor(current))
    }

    internal fun eligibleSelection(minimum: Int): Boolean {
        val ic = connection() ?: return false
        val current = snapshot(ic) ?: return false
        val target = current.takeIf { it.hasSelection }?.target(maximumCharacters) ?: return false
        return target.trimmed.isNotEmpty() && !target.belowMinimum(minimum) && !current.formatted(target.start, target.end)
    }

    private var cancel: (() -> Unit)? = null
    private var edit: Edit? = null
    private var generation = 0
    private var working = false
    private var replacingRange = false
    val state: KeyboardEditState
        get() = when {
            working -> KeyboardEditState.WORKING
            edit?.applied == true -> KeyboardEditState.UNDO
            edit != null -> KeyboardEditState.REDO
            else -> KeyboardEditState.READY
        }

    internal fun belowMinimum(minimum: Int): Boolean {
        val current = connection()?.let { snapshot(it) } ?: return false
        return target(current)?.belowMinimum(minimum) == true
    }

    fun click(
        style: String? = null,
        expected: Pair<Int, Int>? = null,
        minimumCharacters: Int = 1,
        beforeSending: () -> Boolean = { true },
    ) {
        if (working) return
        val ic = connection() ?: return
        val info = editor() ?: return
        val current = snapshot(ic) ?: return feedback(R.string.keyboard_proofread_plain)
        if (expected != null && current.selection != expected && current.selection != (expected.second to expected.first)) {
            return feedback(R.string.keyboard_proofread_changed)
        }
        start(ic, info, current, style, minimumCharacters, beforeSending)
    }

    fun toggleEdit() {
        if (working) return
        val previous = edit ?: return
        val ic = connection()
        val current = ic?.let { snapshot(it, previous.end - previous.target.start + ANCHOR + 1) }
        if (ic != null && ic === previous.connection && editor() === previous.editor && current != null && previous.matches(current)) {
            toggle(ic, current, previous)
        } else {
            forget()
            feedback(R.string.keyboard_proofread_changed)
        }
    }

    private fun start(
        ic: InputConnection,
        info: EditorInfo,
        current: Snapshot,
        style: String?,
        minimumCharacters: Int,
        beforeSending: () -> Boolean,
    ) {
        val confirmed = insertion
        if (!current.hasSelection && confirmed != null && confirmed.ic === ic && confirmed.info === info &&
            confirmed.target.end == current.selection.second && !current.contains(confirmed.target)) {
            clearInsertion()
            onStateChanged()
            return feedback(R.string.keyboard_proofread_changed)
        }
        val target = target(current) ?: return feedback(
            if (current.hasSelection) R.string.keyboard_proofread_large else R.string.keyboard_proofread_select_long,
        )
        val text = target.trimmed
        if (target.belowMinimum(minimumCharacters)) return onTooShort(minimumCharacters)
        val refusal = when {
            text.isEmpty() -> R.string.keyboard_proofread_empty
            current.formatted(target.start, target.end) -> R.string.keyboard_proofread_plain
            else -> null
        }
        if (refusal != null) return feedback(refusal)
        val field = EditorTarget(fieldEpoch(), ic, info)
        if (!beforeSending()) return
        val stamp = ++generation
        working = true
        val complete = complete@{ result: TextImprovementResult ->
            if (stamp != generation) return@complete false
            cancel = null
            working = false
            try {
                if (!field.matches(fieldEpoch(), connection(), editor()) || current != snapshot(ic)) {
                    feedback(R.string.keyboard_proofread_changed)
                    false
                } else receive(ic, info, current, target, result, minimumCharacters)
            } finally {
                onStateChanged()
            }
        }
        val stop = request(text, info, style, complete)
        if (stamp != generation || !working) return
        cancel = stop
        if (stop == null) {
            working = false
            feedback(R.string.keyboard_proofread_failed)
        }
        onStateChanged()
    }

    private fun maximumFor(current: Snapshot) =
        if (current.hasSelection) maximumCharacters else minOf(maximumCharacters, MAX_KEYBOARD_PARAGRAPH_EDIT)

    private fun receive(
        ic: InputConnection, info: EditorInfo, current: Snapshot, target: Target,
        result: TextImprovementResult, minimumCharacters: Int,
    ): Boolean {
        val notice = when (result.status) {
            TextImprovementStatus.UNCHANGED -> R.string.keyboard_proofread_unchanged
            TextImprovementStatus.TOO_SHORT -> {
                onTooShort(minimumCharacters)
                return false
            }
            TextImprovementStatus.TOO_LONG -> R.string.keyboard_proofread_large
            TextImprovementStatus.UNAVAILABLE, TextImprovementStatus.DISABLED_APP -> R.string.keyboard_proofread_unavailable
            TextImprovementStatus.FAILED -> R.string.keyboard_proofread_failed
            TextImprovementStatus.OK -> null
        }
        if (notice != null) {
            feedback(notice)
            return result.status == TextImprovementStatus.UNCHANGED
        }
        val output = result.text?.trim()?.takeIf {
            it.isNotBlank() && it.codePointCount(0, it.length) <= maximumCharacters * 2
        }
        if (output == null) {
            feedback(R.string.keyboard_proofread_failed)
            return false
        }
        val revised = target.text.takeWhile(Char::isWhitespace) + output + target.text.takeLastWhile(Char::isWhitespace)
        if (revised == target.text) {
            feedback(R.string.keyboard_proofread_unchanged)
            return true
        }
        return apply(ic, info, current, target, revised)
    }

    private fun apply(ic: InputConnection, info: EditorInfo, current: Snapshot, target: Target, revised: String): Boolean {
        val selected = current.selection
        val end = target.start + revised.length
        val position = end to end
        if (!replace(ic, target.start, target.end, revised, selected, position)) {
            feedback(R.string.keyboard_proofread_failed)
            return false
        }
        val originalEnd = maxOf(selected.first, selected.second)
        val undoPosition = originalEnd to originalEnd
        val local = target.start - current.offset
        val localEnd = target.end - current.offset
        edit = Edit(ic, info, target, revised, undoPosition, position,
            current.text.substring((local - ANCHOR).coerceAtLeast(0), local),
            current.text.substring(localEnd, (localEnd + ANCHOR).coerceAtMost(current.text.length)))
        onApplied()
        feedback(R.string.keyboard_proofread_applied)
        return true
    }

    private fun toggle(ic: InputConnection, current: Snapshot, previous: Edit) {
        val apply = !previous.applied
        val position = if (apply) previous.revisedSelection else previous.originalSelection
        val value = if (apply) previous.revised else previous.target.text
        if (replace(ic, previous.target.start, previous.end, value, current.selection, position)) {
            previous.applied = apply
            onApplied()
            feedback(if (apply) R.string.keyboard_proofread_applied else R.string.keyboard_proofread_undone)
        } else {
            forget()
            feedback(R.string.keyboard_proofread_failed)
        }
        onStateChanged()
    }

    fun selectionChanged(start: Int, end: Int) {
        // Some editors report our intermediate selection synchronously inside the batch.
        if (replacingRange) return
        insertion?.let { voice ->
            if (start != voice.target.end || end != start) {
                val live = runCatching { connection()?.let { EditorCommands.surrounding(it, 0, 0) } }.getOrNull()
                if (live == null || live.offset + live.selectionEnd != voice.target.end ||
                    live.selectionStart != live.selectionEnd) {
                    clearInsertion()
                    onStateChanged()
                }
            }
        }
        val previous = edit ?: return
        if (previous.sameSelection(start to end)) return
        val live = runCatching { connection()?.let { EditorCommands.surrounding(it, 0, 0) } }.getOrNull() ?: return
        if (!previous.sameSelection((live.offset + live.selectionStart) to (live.offset + live.selectionEnd))) forget()
    }

    fun reset() {
        val needsRefresh = working || edit != null
        edit = null
        clearInsertion()
        cancelRequest()
        if (needsRefresh) onStateChanged()
    }

    private fun cancelRequest() {
        generation++
        working = false
        val previous = cancel
        cancel = null
        previous?.invoke()
    }

    fun forget() {
        if (edit != null) {
            edit = null
            onStateChanged()
        }
    }

    // InputConnection offsets are UTF-16. A Unicode character may take two units.
    private fun snapshot(ic: InputConnection, limit: Int = maximumCharacters * 2 + ANCHOR + 1): Snapshot? = runCatching {
        EditorCommands.surrounding(ic, limit, limit, InputConnection.GET_TEXT_WITH_STYLES)?.let {
            Snapshot(it.text.toString(), it.offset, it.selectionStart, it.selectionEnd, EditorCommands.formatting(it.text), limit)
        }
    }.getOrNull()

    private fun replace(ic: InputConnection, start: Int, end: Int, value: String,
                        original: Pair<Int, Int>, position: Pair<Int, Int>) = runCatching {
        replacingRange = true
        try {
            EditorCommands.replaceRange(ic, start, end, value, original.first, original.second, position.first, position.second)
        } finally {
            replacingRange = false
        }
    }.getOrDefault(false)

    private data class Target(val start: Int, val text: String) {
        val end get() = start + text.length
        val trimmed = text.trim()
        fun belowMinimum(minimum: Int) = trimmed.isNotEmpty() && trimmed.codePointCount(0, trimmed.length) < minimum
    }

    private data class Snapshot(val text: String, val offset: Int, val start: Int, val end: Int,
                                val styles: List<IntRange>, val limit: Int) {
        val selection get() = (offset + start) to (offset + end)
        val hasSelection get() = start != end

        fun target(maximum: Int): Target? {
            val from: Int
            val until: Int
            if (hasSelection) {
                from = minOf(start, end)
                until = maxOf(start, end)
            } else {
                val previousBreak = maxOf(text.lastIndexOf('\n', start - 1), text.lastIndexOf('\r', start - 1))
                if (previousBreak < 0 && offset > 0) return null
                from = previousBreak + 1
                until = text.indexOfAny(LINE_BREAKS, start).takeIf { it >= 0 }
                    ?: text.length.takeIf { it - start < limit } ?: return null
            }
            val value = text.substring(from, until)
            val trimmed = value.trim()
            return Target(offset + from, value).takeIf { trimmed.codePointCount(0, trimmed.length) <= maximum }
        }

        fun contains(value: Target) = text.regionMatches(value.start - offset, value.text, 0, value.text.length)
        fun formatted(from: Int, until: Int) = styles.any { it.first < until - offset && it.last >= from - offset }

    }

    private data class Edit(val connection: InputConnection, val editor: EditorInfo, val target: Target,
                            val revised: String, val originalSelection: Pair<Int, Int>, val revisedSelection: Pair<Int, Int>,
                            val before: String, val after: String, var applied: Boolean = true) {
        private val value get() = if (applied) revised else target.text
        val end get() = target.start + value.length
        fun sameSelection(range: Pair<Int, Int>): Boolean {
            val selection = if (applied) revisedSelection else originalSelection
            return selection == range || selection.first == range.second && selection.second == range.first
        }

        fun matches(current: Snapshot): Boolean {
            val start = target.start - current.offset - before.length
            return start >= 0 && sameSelection(current.selection) && !current.formatted(target.start, end) &&
                current.text.regionMatches(start, before, 0, before.length) &&
                current.text.regionMatches(start + before.length, value, 0, value.length) &&
                current.text.regionMatches(start + before.length + value.length, after, 0, after.length)
        }
    }

    companion object {
        internal fun paragraphCaretForCorrection(text: SurroundingText, minimum: Int, maximum: Int): Int? {
            val caret = text.selectionEnd
            if (text.selectionStart != caret || text.offset < 0) return null
            val snapshot = Snapshot(text.text.toString(), text.offset, caret, caret, emptyList(), MAX_KEYBOARD_PARAGRAPH_EDIT * 2 + 1)
            val target = snapshot.target(maximum) ?: return null
            return (text.offset + caret).takeIf { target.trimmed.isNotEmpty() && !target.belowMinimum(minimum) }
        }

        private const val ANCHOR = 24
        private val LINE_BREAKS = charArrayOf('\n', '\r')
    }
}
