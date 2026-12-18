package com.govorun.lite.settings

import android.content.Context
import com.govorun.lite.model.settings.BirdClipboardMode
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys

internal object BirdClipboardPreferences {
    internal const val CLIPBOARD_ONLY = "bird_dictation_clipboard_only"
    internal const val INSERT_AND_COPY = "bird_dictation_insert_and_copy"

    fun mode(context: Context): BirdClipboardMode = with(prefs(context)) {
        when {
            getBoolean(CLIPBOARD_ONLY, false) -> BirdClipboardMode.COPY_ONLY
            getBoolean(INSERT_AND_COPY, false) -> BirdClipboardMode.INSERT_AND_COPY
            else -> BirdClipboardMode.INSERT
        }
    }

    fun isClipboardOnly(context: Context) = mode(context) == BirdClipboardMode.COPY_ONLY

    fun setMode(context: Context, mode: BirdClipboardMode) {
        prefs(context).edit()
            .putBoolean(CLIPBOARD_ONLY, mode == BirdClipboardMode.COPY_ONLY)
            .putBoolean(INSERT_AND_COPY, mode == BirdClipboardMode.INSERT_AND_COPY)
            .apply()
    }

    fun isEnabled(context: Context): Boolean = prefs(context)
        .getBoolean(StorageKeys.Key.COPY_BIRD_DICTATION_ON_FAILURE, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(StorageKeys.Key.COPY_BIRD_DICTATION_ON_FAILURE, enabled)
            .apply()
    }

    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
