package com.govorun.lite.util

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences

internal object DictionaryRegexPrefs {
    fun read(context: Context): Boolean = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
        .getBoolean(StorageKeys.Key.DICTIONARY_REGEX, false)

    fun write(context: Context, enabled: Boolean) {
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE).edit()
            .putBoolean(StorageKeys.Key.DICTIONARY_REGEX, enabled)
            .apply()
    }
}
