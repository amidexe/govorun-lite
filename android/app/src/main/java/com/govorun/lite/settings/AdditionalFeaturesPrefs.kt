package com.govorun.lite.settings

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.StorageKeys
import com.govorun.lite.util.VolumeKeyPrefs

internal object AdditionalFeaturesPrefs {
    private const val ENABLED = "additional_features_enabled"
    private val switches = listOf(
        BirdClipboardPreferences.CLIPBOARD_ONLY,
        BirdClipboardPreferences.INSERT_AND_COPY,
        VolumeKeyPrefs.DOUBLE_PRESS,
        StorageKeys.Key.DICTIONARY_REGEX,
        DictationSurfaceSettings.LEGACY_BIRD_ALLOWED,
    )

    fun enabled(context: Context): Boolean = prefs(context).let { values ->
        if (values.contains(ENABLED)) values.getBoolean(ENABLED, false)
        else switches.any { values.getBoolean(it, false) }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().apply {
            putBoolean(ENABLED, enabled)
            if (!enabled) {
                switches.forEach { putBoolean(it, false) }
            }
        }.apply()
    }

    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
