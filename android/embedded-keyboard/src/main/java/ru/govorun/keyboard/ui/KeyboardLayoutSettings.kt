// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductDivider
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSwitchRow

@Composable
internal fun KeyboardUtilityKeySettings(
    utilityKey: KeyboardUtilityKey,
    swapped: Boolean,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    SettingsLinkRow(
        title = "Клавиша «Язык» или «Эмодзи»",
        summary = utilityKey.label,
        onClick = { choosing = true },
    )
    if (utilityKey != KeyboardUtilityKey.HIDDEN) {
        ProductDivider()
        SettingsSwitchRow(
            title = "Поменять местами с запятой",
            summary = "Клавиша «${utilityKey.label}» будет левее запятой.",
            checked = swapped,
            onCheckedChange = { save { putBoolean(KeyboardPreferences.SWAP_COMMA_AND_UTILITY, it) } },
        )
    }
    if (choosing) ProductChoiceSheet(
        title = "Клавиша в нижнем ряду",
        options = KeyboardUtilityKey.entries,
        selected = utilityKey,
        optionLabel = { it.label },
        onDismissRequest = { choosing = false },
        onSelected = { choice -> save { choice.write(this) } },
    )
}
