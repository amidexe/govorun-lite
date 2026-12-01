package com.govorun.lite.overlay

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys

internal object KeyboardBirdPreferences {
    private const val LEFT = "keyboard_bird_on_left"

    fun onLeft(context: Context) = prefs(context).getBoolean(LEFT, false)

    @Synchronized
    fun setOnLeft(context: Context, onLeft: Boolean): Boolean {
        val prefs = prefs(context)
        val previous = prefs.getBoolean(LEFT, false)
        if (previous == onLeft) return true
        val existed = prefs.contains(LEFT)
        if (prefs.edit().putBoolean(LEFT, onLeft).commit()) return true
        // The preference adapter updates memory before writing the document.
        prefs.edit().apply { if (existed) putBoolean(LEFT, previous) else remove(LEFT) }.apply()
        return false
    }

    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
