// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.product.ui.ProductChoiceSheet
import com.product.ui.SettingsLinkRow
import com.product.ui.ProductDivider
import com.product.ui.SettingsSwitchRow

@Composable
internal fun ExtraRowSettings(
    selection: ExtraRow,
    landscapeDigits: Boolean,
    longPressDigits: Boolean,
    config: RowConfig,
    landscapeSymbols: Boolean,
    openSymbols: () -> Unit,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val title = "Дополнительный ряд"
    SettingsLinkRow(title = title, summary = selection.title, onClick = { choosing = true })
    if (choosing) ProductChoiceSheet(title, selection, ExtraRow.entries, ExtraRow::title,
        onSelected = { row ->
            save { setExtraRow(row) }
            choosing = false
        },
        onDismissRequest = { choosing = false },
    )
    if (selection == ExtraRow.SYMBOLS) SymbolRowSetting(config, openSymbols)
    val numberRow = selection == ExtraRow.DIGITS
    if (numberRow) {
        ProductDivider()
        SettingsSwitchRow(
            title = "Показывать и в альбомном режиме",
            checked = landscapeDigits,
            onCheckedChange = { save { putBoolean(KeyboardPreferences.LANDSCAPE_DIGITS, it) } },
        )
    }
    val customDigits = selection == ExtraRow.SYMBOLS && remember(config.text) {
        rowGlyphs(config.text)?.includesDigits() == true
    }
    val alwaysVisible = numberRow && landscapeDigits || customDigits && landscapeSymbols
    ProductDivider()
    SettingsSwitchRow(
        title = "Цифры долгим нажатием",
        summary = if (alwaysVisible) "Цифры уже есть в отдельном ряду."
            else if (numberRow || customDigits) "В альбомном режиме удерживайте букву верхнего ряда."
            else "Удерживайте букву верхнего ряда, чтобы ввести цифру.",
        checked = longPressDigits && !alwaysVisible,
        enabled = !alwaysVisible,
        onCheckedChange = { save { putBoolean(KeyboardPreferences.LONG_PRESS_DIGITS, it) } },
    )
}
