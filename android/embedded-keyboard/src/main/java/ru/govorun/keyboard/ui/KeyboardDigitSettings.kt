// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import com.product.ui.ProductDivider
import com.product.ui.SettingsSwitchRow

@Composable
internal fun KeyboardDigitSettings(
    numberRow: Boolean,
    longPressDigits: Boolean,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    SettingsSwitchRow(
        title = "Дополнительный ряд цифр",
        summary = "Отдельные клавиши 0–9 над буквами.",
        checked = numberRow,
        onCheckedChange = { save { putBoolean("numbers", it) } },
    )
    ProductDivider()
    SettingsSwitchRow(
        title = "Цифры долгим нажатием",
        summary = if (numberRow) "Доступно при выключенном дополнительном ряде."
            else "Удерживайте букву верхнего ряда, чтобы ввести цифру.",
        checked = longPressDigits && !numberRow,
        enabled = !numberRow,
        onCheckedChange = { save { putBoolean(KeyboardPreferences.LONG_PRESS_DIGITS, it) } },
    )
}
