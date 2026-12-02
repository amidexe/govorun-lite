package com.govorun.lite.settings

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys

internal object BirdClipboardPreferences {
    fun isEnabled(context: Context): Boolean = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
        .getBoolean(StorageKeys.Key.COPY_BIRD_DICTATION_ON_FAILURE, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE).edit()
            .putBoolean(StorageKeys.Key.COPY_BIRD_DICTATION_ON_FAILURE, enabled)
            .apply()
    }
}
