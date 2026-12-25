// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.ui.KeyboardClipboardStorage.Entry
import ru.govorun.keyboard.ui.KeyboardClipboardStorage.Snapshot

/** Opt-in recent text from the active IME service is kept in no-backup storage. */
internal class KeyboardClipboard(
    context: Context,
    private val isPinned: (String) -> Boolean,
    private val retentionMillis: (android.content.SharedPreferences) -> Long = { KeyboardClipboardPreferences.retention(it).millis },
    private val canCollect: () -> Boolean = { true },
    private val changed: () -> Unit,
) {
    private val prefs = Appearance.prefs(context)
    private val system = context.getSystemService(ClipboardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val storage = KeyboardClipboardStorage(context)
    private val history = ArrayDeque<Entry>()
    private val expire = Runnable { if (prune()) publish() }
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { readCurrent(fromChange = true) }
    private var listening = false
    private var lastTimestamp: Long? = null
    private var loading = false
    private var loaded = false
    private var pendingRead = false
    private val pendingUnpins = mutableListOf<String>()
    private var generation = 0
    val enabled get() = prefs.getBoolean(CLIPBOARD_HISTORY, false)
    val font get() = KeyboardClipboardPreferences.font(prefs)

    fun listen(available: Boolean) {
        val listen = available && enabled && system != null
        if (listen != listening) {
            listening = listen
            if (listen) system?.addPrimaryClipChangedListener(listener)
            else system?.removePrimaryClipChangedListener(listener)
        }
        if (listen) load()
    }

    fun settingsChanged() {
        if (enabled) {
            if (prune()) publish() else changed()
        }
    }

    fun disable() {
        listen(false)
        reset()
        storage.clear()
        changed()
    }

    fun entries(): List<String> {
        if (!enabled) return emptyList()
        if (prune()) persist()
        return history.map(Entry::text)
    }

    fun remove(texts: Set<String>) {
        if (history.removeAll { it.text in texts }) publish()
    }

    fun edit(original: String, updated: String): Boolean {
        if (!enabled || updated.isBlank() || updated.length > MAX_CLIPBOARD_TEXT) return false
        prune()
        val entry = history.firstOrNull { it.text == original } ?: return false
        if (original != updated) {
            history.removeAll { it.text == updated }
            history[history.indexOf(entry)] = entry.copy(text = updated)
            publish()
        }
        return true
    }

    fun restorePinned(texts: List<String>) {
        if (!enabled || texts.isEmpty()) return
        if (!loaded) {
            pendingUnpins.addAll(texts)
            load()
            return
        }
        val now = System.currentTimeMillis()
        texts.asReversed().forEach { prepend(it, now) }
        publish()
    }

    fun readCurrent(fromChange: Boolean = false) {
        if (!listening || !enabled) return
        if (!loaded && !fromChange) {
            pendingRead = true
            return
        }
        val clipboard = system ?: return
        val clip = try {
            val description = clipboard.primaryClipDescription ?: return
            if (description.timestamp == lastTimestamp) return
            if (!canCollect() || !description.isPreviewableClipboardText()) {
                // A later catch-up must not import a copy skipped in a private editor.
                lastTimestamp = description.timestamp
                persist()
                return
            }
            clipboard.primaryClip?.takeIf { it.description.isPreviewableClipboardText() } ?: return
        } catch (_: SecurityException) {
            return
        }
        lastTimestamp = clip.description.timestamp
        val now = System.currentTimeMillis()
        val copiedAt = clip.description.timestamp.takeIf { it in 1..now } ?: now
        val texts = (0 until clip.itemCount).asSequence()
            .mapNotNull { clip.getItemAt(it).text?.takeIf { text -> text.length in 1..MAX_CLIPBOARD_TEXT }?.toString() }
            .filter { it.isNotBlank() && !isPinned(it) }
            .distinct().take(KeyboardClipboardPreferences.size(prefs)).toList()
        texts.asReversed().forEach { prepend(it, copiedAt) }
        publish()
    }

    fun close() {
        listen(false)
        reset()
    }

    private fun load() {
        if (loading || loaded || !enabled) return
        loading = true
        val request = generation
        storage.load onLoaded@{ snapshot ->
            if (request != generation || !enabled) return@onLoaded
            loaded = true
            loading = false
            val now = System.currentTimeMillis()
            // A newer copy can arrive while the stored history is loading.
            val receivedCopy = lastTimestamp != null
            val recent = history.mapTo(mutableSetOf(), Entry::text)
            history.addAll(snapshot.entries.filter { it.text !in recent }.map { it.copy(copiedAt = minOf(now, it.copiedAt)) })
            if (!receivedCopy) lastTimestamp = snapshot.lastTimestamp
            val unpinned = pendingUnpins.toList()
            pendingUnpins.clear()
            if (unpinned.isNotEmpty()) restorePinned(unpinned)
            else {
                if (prune() || receivedCopy) persist()
                changed()
            }
            if (pendingRead) {
                pendingRead = false
                readCurrent()
            }
        }
    }

    private fun reset() {
        generation++
        loading = false
        loaded = false
        pendingRead = false
        pendingUnpins.clear()
        history.clear()
        main.removeCallbacks(expire)
        lastTimestamp = null
    }

    private fun prepend(text: String, copiedAt: Long) {
        history.removeAll { it.text == text }
        history.addFirst(Entry(text, copiedAt))
    }

    private fun prune(): Boolean {
        val now = System.currentTimeMillis()
        val ttl = retentionMillis(prefs)
        val removedExpired = history.removeAll { now - it.copiedAt >= ttl }
        val size = KeyboardClipboardPreferences.size(prefs)
        val overSize = history.size > size
        while (history.size > size) history.removeLast()
        main.removeCallbacks(expire)
        history.minOfOrNull(Entry::copiedAt)?.let {
            main.postDelayed(expire, (it + ttl - now).coerceAtLeast(1))
        }
        return removedExpired || overSize
    }

    private fun persist() {
        if (enabled && loaded) storage.save(Snapshot(history.toList(), lastTimestamp))
    }

    private fun publish() {
        prune()
        persist()
        changed()
    }
}

internal fun ClipDescription.hasClipboardTextMime() =
    hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) || hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)

internal fun ClipDescription.isPreviewableClipboardText() =
    hasClipboardTextMime() && extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) != true
