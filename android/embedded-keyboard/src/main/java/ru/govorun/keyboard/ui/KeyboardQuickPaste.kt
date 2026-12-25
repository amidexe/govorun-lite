// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import ru.govorun.input.EditorCommands
import ru.govorun.keyboard.Appearance

// Only the copy that was pending when an edit began can be dismissed by its result.
// Recording temporarily stops clipboard listening, so the visible offer may already be gone.
internal class PendingPaste {
    var timestamp: Long? = null
        private set

    fun update(next: Long?, listening: Boolean) {
        if (listening) timestamp = next
    }

    fun finish(expected: Long): Boolean {
        if (expected != timestamp) return false
        timestamp = null
        return true
    }
}

/** Shows the current system clip independently of opt-in clipboard history. */
internal class KeyboardQuickPaste(context: Context, private val changed: () -> Unit) {
    data class CurrentClip(val timestamp: Long, val text: String, val used: Boolean)

    private companion object {
        const val OFFER_LIFETIME_MS = 60_000L
        const val EDITOR_CONTEXT = 48
    }

    private data class EditorTail(val start: Int, val end: Int, val fromStart: String, val afterSelection: String)

    private val timer = Handler(Looper.getMainLooper())
    private val expire = Runnable { refresh() }
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val prefs = Appearance.prefs(context)
    private val consumedKey = "keyboard_last_pasted_clip_timestamp"
    private val insertedKey = "keyboard_clip_inserted_timestamp"
    private var consumed = prefs.getLong(consumedKey, -1)
    private var inserted = prefs.getLong(insertedKey, consumed)
    private var active = false
    private var pinned = false
    var pinnedTimestamp: Long? = null
        private set
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { if (active || pinned) refresh() }
    private var offeredTimestamp: Long? = null
    private val pending = PendingPaste()
    val pendingInput get() = pending.timestamp
    var preview: String? = null
        private set
    private var offeredLength = 0
    private var editorEpoch = -1L
    private var editor: InputConnection? = null
    private var editorTail: EditorTail? = null
    val offer: Long? get() = offeredTimestamp?.takeIf(::fresh)

    private fun fresh(timestamp: Long) =
        System.currentTimeMillis() - timestamp in 0 until OFFER_LIFETIME_MS

    fun listen(enabled: Boolean, pinned: Boolean = false) {
        if (clipboard == null || enabled == active && pinned == this.pinned) return
        val wasListening = active || this.pinned
        active = enabled
        this.pinned = pinned
        if (!wasListening) clipboard.addPrimaryClipChangedListener(listener)
        if (!active && !pinned) clipboard.removePrimaryClipChangedListener(listener)
        refresh()
    }

    private fun description() = try {
        clipboard?.primaryClipDescription?.takeIf { it.hasClipboardTextMime() }
    } catch (_: SecurityException) {
        null
    }

    // Only a tap on a specific offer or pinned button authorizes reading a marked clip.
    // Recheck the returned item: the clipboard can change between the two system calls.
    private fun readClip(info: ClipDescription, forPaste: Boolean = false): ClipData? {
        fun allowed(item: ClipDescription) =
            if (forPaste) item.hasClipboardTextMime() else item.isPreviewableClipboardText()
        if (!allowed(info)) return null
        return try {
            clipboard?.primaryClip?.takeIf {
                it.itemCount > 0 && it.description.timestamp == info.timestamp && allowed(it.description)
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun pasteText(expected: Long): String? =
        description()?.takeIf { it.timestamp == expected }?.let { readClip(it, forPaste = true) }
            ?.let(::clipText)?.takeUnless(String::isBlank)

    private fun refresh() {
        val description = if (active || pinned) description() else null
        val timestamp = if (pinned) description?.timestamp else null
        val pinChanged = pinnedTimestamp != timestamp
        pinnedTimestamp = timestamp
        val candidate = description?.takeIf { active && it.timestamp != consumed && fresh(it.timestamp) }
        val text = candidate?.let { readClip(it) }?.let(::clipText)?.takeUnless(String::isBlank)
        timer.removeCallbacks(expire)
        val next = candidate?.takeIf { text != null || !it.isPreviewableClipboardText() }?.timestamp
        if (pinChanged && offeredTimestamp == next) changed()
        pending.update(next, active)
        setOffer(next, text)
        if (next != null) {
            val remaining = OFFER_LIFETIME_MS - (System.currentTimeMillis() - next)
            timer.postDelayed(expire, remaining.coerceIn(1L, OFFER_LIFETIME_MS))
        }
    }

    private fun setOffer(next: Long?, text: String? = null) {
        if (offeredTimestamp == next && offeredLength == (text?.length ?: 0)) return
        offeredTimestamp = next
        offeredLength = text?.length ?: 0
        // Never retain full clipboard contents for a label. Numeric codes and
        // bidirectional controls use a generic paste label.
        preview = if (next == null || text == null) null else text.take(25).trimStart().substringBefore('\n')
            .takeIf { line -> line.isNotBlank() && line.take(24).all { it.isLetter() || it == ' ' || it in ".,!?-" } }
            ?.let { if (it.length <= 24) it else it.take(23).trimEnd() + "…" }
        editorTail = if (text != null) editor?.let { surrounding(it, 0)?.tail() } else null
        changed()
    }

    private fun clipText(clip: ClipData) = (0 until clip.itemCount)
        .mapNotNull { clip.getItemAt(it).text?.toString() }.joinToString("\n")

    fun trackEditor(epoch: Long, connection: InputConnection?) {
        if (editorEpoch == epoch && editor === connection) return
        if (editorEpoch != epoch) pending.update(offer.takeIf { connection != null }, listening = true)
        editorEpoch = epoch
        editor = connection
        editorTail = connection?.takeIf { offer != null && offeredLength > 0 }?.let { surrounding(it, 0)?.tail() }
    }

    fun editorSelectionChanged(epoch: Long, connection: InputConnection?, a: Int, b: Int, c: Int, d: Int) {
        val timestamp = offer ?: return
        if (offeredLength == 0 || connection == null || connection !== editor || epoch != editorEpoch) return
        val previous = editorTail
        val possiblePaste = previous != null && previous.start == minOf(a, b) && previous.end == maxOf(a, b) &&
            c == d && c.toLong() - previous.start == offeredLength.toLong()
        val data = surrounding(connection, if (possiblePaste) offeredLength else 0) ?: return
        val next = data.tail()
        if (next.start != minOf(c, d) || next.end != maxOf(c, d)) return
        editorTail = next
        if (!possiblePaste || previous == null || next.afterSelection != previous.afterSelection) return

        val pasteStart = data.selectionStart - offeredLength
        if (pasteStart < 0 || data.text.editorContextAt(pasteStart) == previous.fromStart) return
        val clip = description()?.takeIf { it.timestamp == timestamp }?.let { readClip(it) } ?: return
        if (clipText(clip).contentEquals(data.text.subSequence(pasteStart, data.selectionStart))) {
            consume(timestamp, pasted = true)
        }
    }

    private fun surrounding(connection: InputConnection, before: Int) =
        runCatching { EditorCommands.surrounding(connection, before, EDITOR_CONTEXT) }.getOrNull()

    private fun SurroundingText.tail(): EditorTail {
        val start = minOf(selectionStart, selectionEnd)
        val end = maxOf(selectionStart, selectionEnd)
        return EditorTail(offset + start, offset + end, text.editorContextAt(start), text.editorContextAt(end))
    }

    private fun CharSequence.editorContextAt(start: Int) =
        subSequence(start, start + minOf(EDITOR_CONTEXT, length - start)).toString()

    fun paste(expected: Long, insert: (String) -> Boolean): Boolean {
        if (offer != expected || !active) return false
        val text = pasteText(expected) ?: run {
            refresh()
            return false
        }
        if (!insert(text)) return false
        consume(expected, pasted = true)
        return true
    }

    fun pastePinned(expected: Long, insert: (String) -> Boolean): Boolean {
        if (pinnedTimestamp != expected) return false
        val text = pasteText(expected) ?: return false
        if (!insert(text)) return false
        if (expected != inserted) consume(expected, pasted = true)
        return true
    }

    fun pastedFromHistory(text: String) {
        val clip = currentClip() ?: return
        if (!clip.used && clip.text == text) consume(clip.timestamp, pasted = true)
        else inputCommitted()
    }

    fun inputCommitted(expected: Long? = pendingInput) {
        if (expected != null && fresh(expected)) consume(expected)
    }

    fun dismiss(timestamp: Long) {
        if (offer == timestamp) consume(timestamp)
    }

    fun currentClip(): CurrentClip? {
        val clip = description()?.let { readClip(it) } ?: return null
        val text = clipText(clip)
        val timestamp = clip.description.timestamp
        return CurrentClip(timestamp, text, used = timestamp == inserted).takeIf { text.isNotBlank() }
    }

    /** Paste exactly the clip whose text the user saw. */
    fun pasteCurrent(expected: CurrentClip, insert: (String) -> Boolean): Boolean {
        if (currentClip() != expected || !insert(expected.text)) return false
        if (!expected.used) consume(expected.timestamp, pasted = true)
        return true
    }

    private fun consume(timestamp: Long, pasted: Boolean = false) {
        if (!pending.finish(timestamp) && !pasted) return
        consumed = timestamp
        if (pasted) inserted = timestamp
        prefs.edit().putLong(consumedKey, timestamp).putLong(insertedKey, inserted).apply()
        if (offeredTimestamp == timestamp) {
            timer.removeCallbacks(expire)
            setOffer(null)
        }
    }
}
