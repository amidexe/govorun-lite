package com.govorun.lite.util

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences

/**
 * Opt-in for volume-down dictation with the keyboard or bird. Recording in another
 * app from the lock screen uses that app's separate volume-key grant.
 */
internal object VolumeKeyPrefs {
    fun isEnabled(context: Context): Boolean =
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE).getBoolean(StorageKeys.Key.VOLUME_KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE).edit().putBoolean(StorageKeys.Key.VOLUME_KEY_ENABLED, enabled).apply()
    }
}
