package com.govorun.lite.util

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys.Key

internal object KeyboardInputPrefs {
    fun fullKeyboardInSearch(context: Context) = prefs(context).getBoolean(Key.FULL_KEYBOARD_IN_SEARCH, false)

    fun setFullKeyboardInSearch(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(Key.FULL_KEYBOARD_IN_SEARCH, enabled).apply()

    fun compactOnVolumeHold(context: Context) = prefs(context).getBoolean(Key.KEYBOARD_COMPACT_ON_VOLUME_HOLD, false)

    fun setCompactOnVolumeHold(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(Key.KEYBOARD_COMPACT_ON_VOLUME_HOLD, enabled).apply()

    fun lastOrdinaryCompact(context: Context) = prefs(context).getBoolean(Key.LAST_ORDINARY_KEYBOARD_COMPACT, false)

    fun rememberOrdinaryCompact(context: Context, compact: Boolean) =
        prefs(context).edit().putBoolean(Key.LAST_ORDINARY_KEYBOARD_COMPACT, compact).apply()

    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
