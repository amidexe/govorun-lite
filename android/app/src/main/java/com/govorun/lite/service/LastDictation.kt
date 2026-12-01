package com.govorun.lite.service

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys

/**
 * «Помнить последнюю диктовку»: on unless the person turned it off (since 2.0.46; before, off until
 * turned on, and a stored choice either way is kept). The last dictated text is kept only in this
 * process's memory — never on disk — so a dictation that could not be inserted can be copied from
 * the home screen. Replaced by the next dictation, dropped when the option is turned off, gone when
 * the process ends. Same rule as the desktop tray item.
 */
internal object LastDictation {
    data class Entry(val text: String, val original: String?, val appliedStyle: String?)

    private var entry: Entry? = null

    // Only the choice is stored; the text never is.
    fun isEnabled(context: Context): Boolean =
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
            .getBoolean(StorageKeys.Key.REMEMBER_LAST_DICTATION, true)

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
            .edit()
            .putBoolean(StorageKeys.Key.REMEMBER_LAST_DICTATION, enabled)
            .apply()
        if (!enabled) entry = null
    }

    @Synchronized
    fun remember(context: Context, value: String, original: String? = null, appliedStyle: String? = null) {
        if (!isEnabled(context)) {
            entry = null
            return
        }
        val text = value.trim().takeIf { it.isNotEmpty() } ?: return
        val other = original?.trim()?.takeIf { it.isNotEmpty() && it != text }
        entry = Entry(text, other, appliedStyle)
    }

    @Synchronized
    fun peek(context: Context): Entry? = entry.takeIf { isEnabled(context) }
}
