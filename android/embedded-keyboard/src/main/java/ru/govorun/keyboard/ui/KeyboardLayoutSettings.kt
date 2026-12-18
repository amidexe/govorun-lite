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
    emojiKey: Boolean,
    swapped: Boolean,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val keyLabel = if (emojiKey) "Эмодзи" else "Язык"
    SettingsLinkRow(
        title = "Клавиша «Язык» или «Эмодзи»",
        summary = keyLabel,
        onClick = { choosing = true },
    )
    ProductDivider()
    SettingsSwitchRow(
        title = "Поменять местами с запятой",
        summary = "Клавиша «$keyLabel» будет левее запятой.",
        checked = swapped,
        onCheckedChange = { save { putBoolean(KeyboardPreferences.SWAP_COMMA_AND_UTILITY, it) } },
    )
    if (choosing) ProductChoiceSheet(
        title = "Клавиша в нижнем ряду",
        options = listOf("Язык", "Эмодзи"),
        selected = keyLabel,
        optionLabel = { it },
        onDismissRequest = { choosing = false },
        onSelected = { save { putBoolean(EMOJI_KEY_IN_LETTERS, it == "Эмодзи") } },
    )
}
