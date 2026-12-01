// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import ru.govorun.keyboard.Appearance

internal const val CLIPBOARD_HISTORY = "keyboard_clipboard_history"
internal const val MAX_CLIPBOARD_TEXT = 4_096

/** Only the opt-in setting is stored. Clipboard text stays in the visible IME's process. */
internal class KeyboardClipboard(context: Context, private val retentionMs: Long = RETENTION_MS,
    private val changed: () -> Unit) {
    private data class Item(val text: String, val expires: Long)
    private val prefs = Appearance.prefs(context)
    private val system = context.getSystemService(ClipboardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val history = ArrayDeque<Item>(MAX_ITEMS)
    private val expire = Runnable { if (prune()) changed() }
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { readCurrent() }
    private var listening = false
    private var timestamp: Long? = null
    val enabled get() = prefs.getBoolean(CLIPBOARD_HISTORY, false)

    fun listen(available: Boolean) {
        val listen = available && enabled && system != null
        if (listen != listening) {
            listening = listen
            if (listen) system?.addPrimaryClipChangedListener(listener)
            else system?.removePrimaryClipChangedListener(listener)
        }
        if (!enabled && history.isNotEmpty()) clear()
    }

    fun clear() {
        history.clear()
        main.removeCallbacks(expire)
        changed()
    }

    fun entries(): List<String> {
        if (!enabled) return emptyList()
        prune()
        return history.map(Item::text)
    }

    fun remove(texts: Set<String>) {
        if (!history.removeAll { it.text in texts }) return
        scheduleExpiry()
        changed()
    }

    fun edit(original: String, updated: String): Boolean {
        if (!enabled || updated.isBlank() || updated.length > MAX_CLIPBOARD_TEXT) return false
        prune()
        val entry = history.firstOrNull { it.text == original } ?: return false
        if (original != updated) {
            history.removeAll { it.text == updated }
            history[history.indexOf(entry)] = entry.copy(text = updated)
            scheduleExpiry()
            changed()
        }
        return true
    }

    fun restorePinned(texts: List<String>) {
        if (!enabled || texts.isEmpty()) return
        prune()
        val expires = SystemClock.elapsedRealtime() + retentionMs
        texts.asReversed().forEach { prepend(it, expires) }
        scheduleExpiry()
        changed()
    }

    fun readCurrent() {
        if (!listening || !enabled) return
        val clipboard = system ?: return
        val clip = try {
            val description = clipboard.primaryClipDescription ?: return
            if (description.timestamp == timestamp || !description.isPlainText()) return
            clipboard.primaryClip?.takeIf { it.description.isPlainText() } ?: return
        } catch (_: SecurityException) {
            return
        }
        timestamp = clip.description.timestamp
        val copiedAt = clip.description.timestamp
        val age = if (copiedAt > 0) (System.currentTimeMillis() - copiedAt).coerceAtLeast(0) else 0
        if (age >= retentionMs) return
        val texts = (0 until clip.itemCount).asSequence()
            .mapNotNull { clip.getItemAt(it).text?.takeIf { text -> text.length in 1..MAX_CLIPBOARD_TEXT }?.toString() }
            .filter(String::isNotBlank).distinct().take(MAX_ITEMS).toList()
        if (texts.isEmpty()) return
        val expires = SystemClock.elapsedRealtime() + retentionMs - age
        prune()
        texts.asReversed().forEach { prepend(it, expires) }
        scheduleExpiry()
        changed()
    }

    private fun prepend(text: String, expires: Long) {
        history.removeAll { it.text == text }
        history.addFirst(Item(text, expires))
        while (history.size > MAX_ITEMS) history.removeLast()
    }

    fun close() {
        listen(false)
        clear()
    }

    private fun ClipDescription.isPlainText() =
        hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) != true

    private fun prune(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val removed = history.removeAll { it.expires <= now }
        scheduleExpiry()
        return removed
    }

    private fun scheduleExpiry() {
        main.removeCallbacks(expire)
        history.minOfOrNull(Item::expires)?.let {
            main.postDelayed(expire, (it - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
    }

    private companion object {
        const val MAX_ITEMS = 10
        const val RETENTION_MS = 60 * 60 * 1_000L
    }
}
