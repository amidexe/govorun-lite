// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2012 The Android Open Source Project
// Modified for Govorun: bounded atomic reads, checked writes and connection-scoped composition.
package ru.govorun.input

import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText

/** Tracks ordinary taps and the last suggestion verified at the same editor caret. */
class WordComposition {
    internal data class WordHistory(val words: List<String> = emptyList(), val adjacent: Boolean = false,
        val afterComma: Boolean = false)
    private data class Owner(val connection: InputConnection, val end: Int, val fresh: Boolean = false,
        val history: WordHistory = WordHistory(), val afterBackspace: Boolean = false,
        val clearLeft: Boolean = false, val clearRight: Boolean = false, val rapidFrom: Int? = null, val followsCommittedSpace: Boolean = false)
    private data class Cursor(val before: String, val position: Int, val right: Int, val clearRight: Boolean) {
        val selected get() = position != right
    }
    private data class Collapse(val left: Int, val right: Int, val to: Int)
    private var pendingCollapse: Collapse? = null
    private val word = StringBuilder()
    private val expected = AospCursorState()
    private var owner: Owner? = null
    private var comma: Owner? = null
    private data class SpaceBoundary(val owner: Owner, val tapTime: Long)
    private var afterSpace: SpaceBoundary? = null

    private var offered: SurroundingText? = null

    /** Showing a suggestion must not edit or decorate text. Keep its verified context until the next edit. */
    internal fun offerWord(connection: InputConnection, spelling: String, snapshot: SurroundingText) {
        val current = owner ?: return
        val caret = snapshot.selectionEnd
        val left = caret - spelling.length
        if (current.connection !== connection || !current.fresh || current.afterBackspace || !current.clearRight || spelling.isEmpty() ||
            !word.contentEquals(spelling) || snapshot.selectionStart != caret || snapshot.offset + caret != current.end ||
            left < 0 || !snapshot.text.subSequence(left, caret).contentEquals(spelling) ||
            snapshot.text.getOrNull(caret)?.isWhitespace() == false || offered != null) return
        // Legacy extracted-text editors may return the entire document even for a bounded request.
        val from = (caret - LOOKBACK).coerceAtMost(left).coerceAtLeast(0)
        val until = (caret + 1).coerceAtMost(snapshot.text.length)
        offered = SurroundingText(snapshot.text.subSequence(from, until).toString(),
            caret - from, caret - from, snapshot.offset + from)
    }

    internal fun offeredSnapshot(connection: InputConnection, spelling: String, end: Int): SurroundingText? {
        val snapshot = offered ?: return null
        if (owner?.connection !== connection || owner?.end != end || !word.contentEquals(spelling)) return null
        // Some editors still support relative reads when the absolute snapshot is unavailable.
        val before = connection.getTextBeforeCursor(spelling.length, 0)
        if (before != null && !before.contentEquals(spelling) || !connection.getSelectedText(0).isNullOrEmpty()) {
            offered = null
            return null
        }
        return snapshot
    }

    /** A committed space ended this field. Keep only two context words until the next physical tap. */
    fun rememberCommittedSpace(connection: InputConnection, before: SurroundingText?, tapTime: Long?) {
        afterSpace = null
        if (tapTime == null || before == null || before.offset < 0 || owner != null) return
        val end = before.selectionEnd
        if (end != before.selectionStart || end != before.text.length || before.text.lastOrNull()?.isLetter() != true) return
        val caret = before.offset + end + 1
        val next = Owner(connection, caret, fresh = true, history = previousWords(before.text, before.offset > 0),
            clearLeft = true, clearRight = true, followsCommittedSpace = true)
        afterSpace = SpaceBoundary(next, tapTime)
        expected.expect(caret, caret)
    }

    internal fun spaceTapTime(connection: InputConnection) =
        afterSpace?.takeIf { it.owner.connection === connection }?.tapTime

    /** A single Backspace may undo our own separator. Never adopt text supplied by an editor. */
    internal fun deleteCommittedSpace(connection: InputConnection, typed: String, history: WordHistory): Boolean? {
        val space = afterSpace?.owner ?: return null
        afterSpace = null
        if (space.connection !== connection || owner != null || typed.isEmpty()) return null
        val cursor = cursor(connection) ?: return null
        if (cursor.selected || !cursor.clearRight || cursor.position != space.end ||
            !cursor.before.endsWith("$typed ")) return null
        val prefix = cursor.before.dropLast(typed.length + 1)
        if (cursor.position != typed.length + 1 && prefix.lastOrNull()?.isWhitespace() != true ||
            previousWords(prefix, cursor.position > cursor.before.length) != history) return null
        if (!connection.deleteSurroundingText(1, 0)) return false
        word.append(typed)
        owner = Owner(connection, space.end - 1, fresh = true, history = history, afterBackspace = true,
            clearLeft = true, clearRight = true)
        pendingCollapse = Collapse(space.end, space.end, space.end - 1)
        expected.expect(space.end - 1, space.end - 1)
        return true
    }

    private var confirmedCaret = false
    internal val ownsWord get() = owner != null
    internal fun ownsWord(connection: InputConnection) = owner?.connection === connection
    internal fun ownedCaret(connection: InputConnection): Int? = owner?.takeIf { it.connection === connection }?.end

    /** Reuse the known word boundaries without a synchronous editor read on DOWN. */
    internal fun ownsIsolatedPrefix(connection: InputConnection, typed: CharSequence): Boolean =
        owner?.let { it.connection === connection && it.fresh && it.clearLeft && it.clearRight &&
            !it.afterBackspace && word.contentEquals(typed) } == true

    internal fun confirmedFreshPrefix(connection: InputConnection): String? =
        if (confirmedCaret && owner?.let { it.fresh && it.connection === connection } == true) word.toString() else null

    internal val needsRapidConfirmation get() = owner?.rapidFrom != null

    internal fun rapidPrefix(connection: InputConnection): String? =
        when {
            owner?.let { it.connection === connection && it.fresh && it.clearRight && !it.afterBackspace } == true -> word.toString()
            afterSpace?.owner?.connection === connection -> ""
            else -> null
        }

    /** Append at the editor's actual selection, including when an earlier cursor update is still in flight. */
    fun appendRapidLetterInBatch(connection: InputConnection, text: String): Boolean? {
        val current = owner ?: afterSpace?.owner ?: return null
        afterSpace = null
        if (current.connection !== connection || !current.fresh || !current.clearRight || current.afterBackspace ||
            text.singleOrNull()?.isLetter() != true) return null
        offered = null
        if (!connection.commitText(text, 1)) {
            finish(connection)
            return false
        }
        val end = current.end + text.length
        // The first letter can also be acknowledged after the next key.
        val firstAppend = current.rapidFrom ?: if (word.length == 1) current.end else end
        word.append(text)
        owner = current.copy(end = end, rapidFrom = firstAppend)
        expected.expect(end, end)
        confirmedCaret = false
        return true
    }

    /** Validate rapid taps against the editor before using the accumulated word for suggestions. */
    internal fun settleRapidPrefix(connection: InputConnection, around: SurroundingText?): Boolean {
        val current = owner?.takeIf { it.connection === connection && it.rapidFrom != null } ?: return true
        if (around == null) return true
        val end = around.selectionEnd
        if (around.selectionStart != end || around.offset + end != current.end ||
            !around.text.subSequence(0, end).endsWith(word)) {
            finish(connection)
            return false
        }
        owner = current.copy(rapidFrom = null)
        confirmedCaret = true
        return true
    }

    /** Android may reconnect the same editor while an IME-owned word is still being typed. */
    internal fun resumeAfterRestart(connection: InputConnection, typed: CharSequence): Boolean {
        val previous = owner ?: return false
        if (!previous.fresh || previous.afterBackspace || word.isEmpty() || !word.contentEquals(typed)) return false
        val cursor = cursor(connection) ?: return false
        if (cursor.selected || !cursor.clearRight || cursor.position != previous.end || tailWord(cursor) != word.toString()) return false
        val prefix = cursor.before.dropLast(word.length)
        if (previousWords(prefix, cursor.position > cursor.before.length) != previous.history) return false
        offered = null
        owner = previous.copy(connection = connection, rapidFrom = null, followsCommittedSpace = false)
        afterSpace = null
        comma = null
        confirmedCaret = false
        expected.reset()
        pendingCollapse = null
        expected.expect(cursor.position, cursor.position)
        return true
    }

    internal fun correctionHistory(connection: InputConnection, typed: CharSequence): WordHistory? =
        owner?.takeIf { it.connection === connection && it.fresh && word.contentEquals(typed) }?.history

    fun type(connection: InputConnection, text: String, enabled: Boolean): Boolean {
        connection.beginBatchEdit()
        return try { typeInBatch(connection, text, enabled) }
        finally { connection.endBatchEdit() }
    }

    internal fun typeInBatch(connection: InputConnection, text: String, enabled: Boolean,
        beforeEdit: SurroundingText? = null, spaceBefore: Boolean = false): Boolean {
        offered = null
        val letters = text.isNotEmpty() && text.codePoints().allMatch(Character::isLetter)
        val current = owner
        // Letters are inserted at the editor's actual caret. Correction validates the live word separately.
        val cursor = when {
            !enabled -> null
            beforeEdit != null -> cursor(connection, beforeEdit)
            letters && confirmedCaret && current?.connection === connection -> Cursor(word.toString(), current.end, current.end, current.clearRight)
            else -> cursor(connection)
        }
        // Replacing a whole selection starts a new word. A partial selection still edits existing text.
        val replacing = cursor?.selected == true && cursor.clearRight && text.length == 1 &&
            (cursor.position == 0 || cursor.before.lastOrNull()?.isWhitespace() == true)
        if (cursor == null || cursor.selected && !replacing || !letters) {
            if (!finish(connection)) return false
            val accepted = connection.commitText(text, 1)
            if (accepted && enabled && cursor != null && !cursor.selected) {
                expected.expect(cursor.position + text.length, cursor.position + text.length)
                if (text == "," && cursor.before.lastOrNull()?.isLetter() == true)
                    comma = Owner(connection, cursor.position + 1)
                else if (text.lastOrNull()?.isLetter() == true) reopen(connection)
            }
            return accepted
        }
        val spacing = comma
        comma = null
        if (!cursor.selected && (spaceBefore || spacing?.connection === connection &&
                spacing.end == cursor.position && cursor.before.endsWith(','))) {
            if (!finish(connection)) return false
            val accepted = connection.commitText(" $text", 1)
            if (accepted) reopenInBatch(connection, fresh = true)
            return accepted
        }
        val previous = word.toString()
        val continuing = !cursor.selected && current?.connection === connection && current.end == cursor.position &&
            cursor.before.endsWith(previous)
        var fresh = current?.fresh == true && continuing
        if (!continuing) {
            if (!finish(connection)) return false
            val preceding = tailWord(cursor)
            fresh = preceding.isNullOrEmpty()
            if (preceding != null && preceding.isNotEmpty()) {
                word.append(preceding)
            }
        }
        val accepted = connection.commitText(text, 1)
        if (accepted) {
            word.append(text)
            val history = if (continuing) current?.history ?: WordHistory()
                else if (fresh) previousWords(cursor.before, cursor.position > cursor.before.length) else WordHistory()
            val clearLeft = if (continuing) current?.clearLeft == true else
                cursor.position == 0 || cursor.before.lastOrNull()?.isWhitespace() == true
            owner = Owner(connection, cursor.position + text.length, fresh, history,
                clearLeft = clearLeft, clearRight = cursor.clearRight)
            if (replacing) pendingCollapse = Collapse(cursor.position, cursor.right, cursor.position + text.length)
            expected.expect(cursor.position + text.length, cursor.position + text.length)
        }
        else {
            finish(connection)
        }
        return accepted
    }

    /** Delete only the final grapheme. Earlier characters and their formatting stay in the editor. */
    fun deleteLast(connection: InputConnection, previousGrapheme: (String) -> Int): Boolean? {
        val current = owner ?: return null
        val previous = word.toString()
        if (current.connection !== connection || previous.isEmpty()) return null
        val cursor = cursor(connection) ?: return null
        if (cursor.selected || cursor.position != current.end || !cursor.before.endsWith(previous)) return null
        connection.beginBatchEdit()
        return try {
            offered = null
            val nextLength = previousGrapheme(previous)
            val removed = previous.length - nextLength
            val accepted = connection.deleteSurroundingText(removed, 0)
            if (accepted) {
                word.setLength(nextLength)
                val end = cursor.position - removed
                owner = current.copy(end = end, afterBackspace = true, rapidFrom = null)
                pendingCollapse = Collapse(cursor.position, cursor.position, end)
                expected.expect(end, end)
            }
            if (!accepted || word.isEmpty()) finish(connection)
            accepted
        } finally { connection.endBatchEdit() }
    }

    /** Resume a word at the caret without selecting it. */
    fun reopen(connection: InputConnection, afterBackspace: Boolean = false): Boolean {
        connection.beginBatchEdit()
        return try { reopenInBatch(connection, afterBackspace = afterBackspace) }
        finally { connection.endBatchEdit() }
    }

    private fun reopenInBatch(connection: InputConnection, fresh: Boolean = false, afterBackspace: Boolean = false): Boolean {
        if (!finish(connection)) return false
        val cursor = cursor(connection) ?: return false
        if (cursor.selected) return false
        val previous = tailWord(cursor)?.takeIf(String::isNotEmpty) ?: return false
        word.append(previous)
        val history = if (fresh) previousWords(cursor.before.dropLast(previous.length),
            cursor.position > cursor.before.length) else WordHistory()
        owner = Owner(connection, cursor.position, fresh, history, afterBackspace = afterBackspace, clearRight = cursor.clearRight)
        expected.expect(cursor.position, cursor.position)
        return true
    }

    class Correction internal constructor(private val connection: InputConnection, val end: Int,
        val original: String, val corrected: String, private val delimiter: String) {
        private val inserted get() = corrected + delimiter
        fun matches(ic: InputConnection, start: Int, word: String, snapshot: android.view.inputmethod.SurroundingText): Boolean {
            val local = start - snapshot.offset
            return connection === ic && word == corrected && start == end - inserted.length &&
                local >= 0 && local + inserted.length <= snapshot.text.length &&
                snapshot.text.subSequence(local, local + inserted.length).toString() == inserted
        }

        fun restore(ic: InputConnection): Boolean {
            if (connection !== ic) return false
            val snapshot = EditorCommands.surrounding(ic, inserted.length, 0) ?: return false
            if (snapshot.selectionStart != snapshot.selectionEnd || snapshot.offset + snapshot.selectionEnd != end ||
                !snapshot.text.subSequence(0, snapshot.selectionEnd).endsWith(inserted)) return false
            return replaceAtEnd(ic, inserted, original + delimiter, end)
        }
    }

    /** Correct only a freshly typed word whose full text and caret still match the owned range. */
    fun correct(connection: InputConnection, delimiter: String, replacement: (String) -> String?): Correction? =
        correct(connection, delimiter, 4..24) { word, _ -> replacement(word) }

    internal fun correct(connection: InputConnection, delimiter: String, lengths: IntRange,
        beforeEdit: SurroundingText? = null, rangeAllowed: (CharSequence, Int, Int) -> Boolean = { _, _, _ -> true }, replacement: (String, WordHistory) -> String?): Correction? {
        val current = owner?.takeIf { it.connection === connection && it.fresh && !it.afterBackspace } ?: return null
        if (word.length !in lengths) return null
        val original = word.toString()
        val live = beforeEdit ?: EditorCommands.surrounding(connection, LOOKBACK, 1)
        val around = live ?: offeredSnapshot(connection, original, current.end) ?: return null
        val caret = around.selectionEnd
        if (around.selectionStart != caret || around.offset + caret != current.end ||
            !around.text.subSequence(0, caret).endsWith(original)) return null
        fun tokenPart(ch: Char?) = ch?.let { it.isLetterOrDigit() || it in "@./_-'’" } == true
        val left = caret - original.length
        if ((left == 0 && around.offset != 0) || tokenPart(around.text.getOrNull(left - 1)) ||
            tokenPart(around.text.getOrNull(caret)) || !rangeAllowed(around.text, left, caret)) return null
        val history = if (lengths.first == 1) previousWords(around.text.subSequence(0, left), around.offset > 0)
            else WordHistory()
        val corrected = replacement(original, history) ?: return null
        val inserted = corrected + delimiter
        if (!replaceAtEnd(connection, original, inserted, current.end)) {
            finish(connection)
            return null
        }
        offered = null
        owner = null
        confirmedCaret = false
        word.setLength(0)
        val start = current.end - original.length
        if (corrected != original) {
            // The text is already committed. The editor decides how to display the correction.
            connection.commitCorrection(CorrectionInfo(start, original, inserted))
        }
        val end = start + inserted.length
        expected.expect(end, end)
        comma = if (delimiter == ",") Owner(connection, end) else null
        return Correction(connection, end, original, corrected, delimiter)
    }

    fun finish(connection: InputConnection?): Boolean {
        val previous = owner
        afterSpace = null
        offered = null
        owner = null
        confirmedCaret = false
        comma = null
        word.setLength(0)
        pendingCollapse = null
        expected.reset()
        return previous?.connection !== connection || connection == null || connection.finishComposingText()
    }

    fun onSelectionChanged(connection: InputConnection?, oldStart: Int, oldEnd: Int,
        start: Int, end: Int, composingStart: Int = -1, composingEnd: Int = -1): Boolean {
        val delayed = expected.isBelatedExpectedUpdate(oldStart, start, oldEnd, end)
        comma?.let { if (it.connection !== connection || (!delayed && (start != it.end || end != it.end))) comma = null }
        afterSpace?.let { if (it.owner.connection !== connection || !delayed) afterSpace = null }
        val previous = owner ?: return false
        val acknowledged = previous.connection === connection && delayed && start == previous.end && end == previous.end
        // A deletion or selection replacement can be reported after a subsequent letter.
        // That reversal is outside the normal monotone cursor range. Verify the actual field
        // before consuming one stale callback, even when its coordinates match our edit.
        val collapse = pendingCollapse
        if (collapse != null && previous.connection === connection && start == end &&
            composingStart == -1 && composingEnd == -1 &&
            minOf(oldStart, oldEnd) == collapse.left && maxOf(oldStart, oldEnd) == collapse.right &&
            end in collapse.to until previous.end) {
            pendingCollapse = null
            val live = cursor(previous.connection)
            if (live != null && !live.selected && live.position == previous.end && live.clearRight &&
                live.before.endsWith(word)) return true
            finish(connection)
            return false
        }
        if (previous.connection !== connection || !delayed || offered != null && !acknowledged) {
            finish(connection)
            return false
        }
        if (acknowledged) {
            pendingCollapse = null
            confirmedCaret = previous.rapidFrom == null && composingStart == -1 && composingEnd == -1
            if (composingStart >= 0 || composingEnd >= 0) offered = null
        }
        val earlierAppend = previous.rapidFrom?.let { first ->
            previous.connection === connection && delayed && oldStart == oldEnd && oldEnd <= end &&
                start == end && end in first until previous.end && composingStart == -1 && composingEnd == -1
        } == true
        // Android may still report the committed space after the first letter is already in the editor.
        val earlierSpace = previous.followsCommittedSpace && delayed && previous.connection === connection &&
            oldStart == oldEnd && oldEnd == end - 1 && start == end && end == previous.end - word.length &&
            composingStart == -1 && composingEnd == -1
        return acknowledged || earlierAppend || earlierSpace
    }

    private fun tailWord(cursor: Cursor): String? {
        return AospWordRange.beforeCursor(cursor.before, cursor.position, LOOKBACK)
    }

    private fun cursor(connection: InputConnection, beforeEdit: SurroundingText? = null): Cursor? {
        val snapshot = beforeEdit ?: EditorCommands.surrounding(connection, LOOKBACK, 1) ?: return null
        val left = minOf(snapshot.selectionStart, snapshot.selectionEnd)
        val right = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
        return Cursor(snapshot.text.subSequence((left - LOOKBACK).coerceAtLeast(0), left).toString(),
            snapshot.offset + left, snapshot.offset + right, snapshot.text.getOrNull(right)?.isWhitespace() != false)
    }

    companion object {
        private const val LOOKBACK = 128
        private val historyWords = Regex("[\\p{L}\\p{N}]+")

        private fun previousWords(before: CharSequence, clipped: Boolean): WordHistory {
            val boundary = before.indexOfLast { it in ".!?;\n" }
            val words = historyWords.findAll(before, boundary + 1)
                .filterNot { clipped && boundary < 0 && it.range.first == 0 }
                .map { it.value }.toList().takeLast(2)
            val previous = before.lastOrNull { !it.isWhitespace() }
            return WordHistory(words, previous?.isLetter() == true, previous == ',')
        }

        /** Use Android's composing replacement atomically, never delete the original first. */
        fun replaceAtEnd(connection: InputConnection, previous: String, replacement: String, end: Int?): Boolean {
            if (end == null || end < previous.length) return false
            if (previous.isEmpty()) return connection.commitText(replacement, 1)
            return EditorCommands.batch(connection) {
                if (!connection.setComposingRegion(end - previous.length, end)) return@batch false
                try { connection.commitText(replacement, 1) } finally { connection.finishComposingText() }
            }
        }
    }
}
