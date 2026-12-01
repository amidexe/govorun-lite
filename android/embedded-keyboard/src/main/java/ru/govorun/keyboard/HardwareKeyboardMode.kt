package ru.govorun.keyboard

import android.content.SharedPreferences
import androidx.annotation.StringRes

enum class HardwareKeyboardMode(@StringRes internal val label: Int) {
    SYSTEM(R.string.hardware_keyboard_system),
    COMPACT(R.string.keyboard_compact_panel),
    FULL(R.string.hardware_keyboard_full);

    companion object {
        internal const val PREF = "hardware_keyboard_mode"

        internal fun read(prefs: SharedPreferences): HardwareKeyboardMode {
            val value = prefs.getString(PREF, null)
            return entries.firstOrNull { it.name == value } ?: SYSTEM
        }
    }
}
