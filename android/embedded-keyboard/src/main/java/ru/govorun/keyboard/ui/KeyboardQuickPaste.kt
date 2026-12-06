// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import ru.govorun.keyboard.Appearance

/** Shows the current system clip independently of opt-in clipboard history. */
internal class KeyboardQuickPaste(context: Context, private val changed: () -> Unit) {
    data class CurrentClip(val timestamp: Long, val text: String, val used: Boolean)

    private companion object {
        const val OFFER_LIFETIME_MS = 60_000L
    }

    private val timer = Handler(Looper.getMainLooper())
    private val expire = Runnable { refresh() }
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val prefs = Appearance.prefs(context)
    private val consumedKey = "keyboard_last_pasted_clip_timestamp"
    private val insertedKey = "keyboard_clip_inserted_timestamp"
    private var consumed = prefs.getLong(consumedKey, -1)
    private var inserted = prefs.getLong(insertedKey, consumed)
    private var active = false
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { if (active) refresh() }
    private var offeredTimestamp: Long? = null
    val offer: Long? get() = offeredTimestamp?.takeIf(::fresh)

    private fun fresh(timestamp: Long) =
        System.currentTimeMillis() - timestamp in 0 until OFFER_LIFETIME_MS

    fun listen(enabled: Boolean) {
        if (enabled == active || clipboard == null) return
        active = enabled
        if (enabled) {
            clipboard.addPrimaryClipChangedListener(listener)
            refresh()
        } else {
            timer.removeCallbacks(expire)
            clipboard.removePrimaryClipChangedListener(listener)
            setOffer(null)
        }
    }

    private fun current(): ClipData? = try {
        val description = clipboard?.primaryClipDescription
        if (description == null || !eligible(description)) null
        else clipboard.primaryClip?.takeIf { eligible(it.description) && it.itemCount > 0 }
    } catch (_: SecurityException) {
        null
    }

    private fun eligible(description: ClipDescription) =
        active && description.timestamp != consumed && description.isClipboardText() &&
            fresh(description.timestamp)

    private fun refresh() {
        val clip = current()
        val first = clip?.let { data ->
            (0 until data.itemCount).firstNotNullOfOrNull { data.getItemAt(it).text?.takeUnless(CharSequence::isBlank) }
        }
        timer.removeCallbacks(expire)
        val next = clip?.description?.timestamp?.takeIf { first != null }
        setOffer(next)
        if (next != null) {
            val remaining = OFFER_LIFETIME_MS - (System.currentTimeMillis() - next)
            timer.postDelayed(expire, remaining.coerceIn(1L, OFFER_LIFETIME_MS))
        }
    }

    private fun setOffer(next: Long?) {
        if (offeredTimestamp == next) return
        offeredTimestamp = next
        changed()
    }

    private fun clipText(clip: ClipData) = (0 until clip.itemCount)
        .mapNotNull { clip.getItemAt(it).text?.toString() }.joinToString("\n")

    fun paste(expected: Long, insert: (String) -> Boolean): Boolean {
        val clip = current()
        if (clip == null || offer != expected || clip.description.timestamp != expected) {
            refresh()
            return false
        }
        val text = clipText(clip)
        if (text.isBlank() || !insert(text)) return false
        consume(expected, pasted = true)
        return true
    }

    fun pastedFromHistory(text: String) {
        val clip = currentClip() ?: return
        if (!clip.used && clip.text == text) consume(clip.timestamp, pasted = true)
    }

    fun dismiss(timestamp: Long) {
        if (offer == timestamp) consume(timestamp)
    }

    fun currentClip(): CurrentClip? {
        val clip = try {
            clipboard?.primaryClipDescription?.takeIf { it.isClipboardText() } ?: return null
            clipboard.primaryClip?.takeIf { it.description.isClipboardText() }
        } catch (_: SecurityException) {
            null
        } ?: return null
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
        consumed = timestamp
        if (pasted) inserted = timestamp
        prefs.edit().putLong(consumedKey, timestamp).putLong(insertedKey, inserted).apply()
        if (offeredTimestamp == timestamp) {
            timer.removeCallbacks(expire)
            setOffer(null)
        }
    }
}
