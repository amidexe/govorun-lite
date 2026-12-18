// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import com.product.ui.ProductDivider
import com.product.ui.SettingsSwitchRow

internal data class KeyboardSpaceGestureOptions(
    val trackpad: Boolean,
    val languageSwipe: Boolean,
) {
    companion object {
        fun read(prefs: SharedPreferences) = KeyboardSpaceGestureOptions(
            KeyboardPreferences.spaceCursorEnabled(prefs),
            KeyboardPreferences.spaceLanguageSwipeEnabled(prefs),
        )
    }
}

@Composable
internal fun KeyboardSpaceGestureSettings(
    values: KeyboardSpaceGestureOptions,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    SettingsSwitchRow(
        title = "Управление курсором",
        summary = "Удерживайте пробел и ведите палец влево или вправо. Для точного перемещения ведите медленнее.",
        checked = values.trackpad,
        onCheckedChange = { enabled -> save { putBoolean(KeyboardPreferences.CURSOR, enabled) } },
    )
    ProductDivider()
    SettingsSwitchRow(
        title = "Смена языка свайпом",
        summary = "Проведите влево или вправо по пробелу.",
        checked = values.languageSwipe,
        onCheckedChange = { enabled -> save { putBoolean(KeyboardPreferences.LANGUAGE_SWIPE, enabled) } },
    )
}
