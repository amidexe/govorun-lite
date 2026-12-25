package com.govorun.lite.util

import android.content.Context
import com.govorun.lite.model.settings.MicrophoneMode
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys.Key

internal object MicrophonePrefs {
    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)

    // A previous Automatic choice could shadow an older, explicit Phone value.
    fun headset(context: Context) = prefs(context).let {
        it.getBoolean(Key.HEADSET_MICROPHONE, true) || it.getBoolean(Key.AUTOMATIC_MICROPHONE, false)
    }

    fun mode(context: Context) = if (headset(context)) MicrophoneMode.HEADSET else MicrophoneMode.PHONE

    fun setMode(context: Context, mode: MicrophoneMode) {
        prefs(context).edit()
            .remove(Key.AUTOMATIC_MICROPHONE)
            .putBoolean(Key.HEADSET_MICROPHONE, mode == MicrophoneMode.HEADSET)
            .apply()
    }

    fun pauseMedia(context: Context) = prefs(context).getBoolean(Key.PAUSE_MEDIA_FOR_DICTATION, true)

    fun setPauseMedia(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(Key.PAUSE_MEDIA_FOR_DICTATION, enabled).apply()
    }
}
