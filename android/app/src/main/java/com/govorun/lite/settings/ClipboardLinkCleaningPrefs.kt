package com.govorun.lite.settings

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import ru.govorun.keyboard.Appearance

internal object ClipboardLinkCleaningPrefs {
    fun read(context: Context): Boolean = prefs(context).let {
        val key = StorageKeys.Key.CLIPBOARD_CLEAN_LINKS
        if (it.contains(key)) it.getBoolean(key, false)
        else Appearance.prefs(context).getBoolean(key, false)
    }

    fun write(context: Context, enabled: Boolean): Boolean =
        prefs(context).edit().putBoolean(StorageKeys.Key.CLIPBOARD_CLEAN_LINKS, enabled).commit()

    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
