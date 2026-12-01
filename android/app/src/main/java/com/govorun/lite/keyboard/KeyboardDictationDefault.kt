package com.govorun.lite.keyboard

import android.content.Context
import android.content.SharedPreferences
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.util.RecordingModePrefs

internal object KeyboardDictationDefault {
    private const val LEGACY = "keyboard_dictation_improvement_default"

    fun migrate(context: Context, legacy: SharedPreferences) {
        if (!legacy.contains(LEGACY) || GovorunPreferences.unavailable(context)) return
        val state = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
        val migrated = "keyboard_dictation_default_migrated"
        if (state.getBoolean(migrated, false)) return
        val own = StylizationServerPreferences.mode(context) == StylizationServerMode.SELF_HOSTED
        val enabled = if (own) StylizationServerPreferences.stylizationEnabled(context)
            else com.govorun.lite.util.Prefs.isStylizationEnabled(context)
        if (enabled) {
            if (legacy.getBoolean(LEGACY, false)) RecordingModePrefs.enableStylizationMode(context)
            else if (own) StylizationServerPreferences.setStylizationEnabled(context, false)
            else com.govorun.lite.util.Prefs.setStylizationEnabled(context, false)
        }
        state.edit().putBoolean(migrated, true).apply()
    }
}
