// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.product.ui.ProductAlertDialog
import com.product.ui.SettingsLinkRow
import kotlin.math.roundToInt

private fun holdLabel(value: Int) = if (value == 0) "Выключено" else "$value мс"

@Composable
internal fun KeyboardHoldSetting(current: Int, save: (Int) -> Unit) {
    val title = "Длительность долгого нажатия"
    var open by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableIntStateOf(current) }
    SettingsLinkRow(title = title, summary = holdLabel(current), onClick = {
        draft = current
        open = true
    })
    if (!open) return
    ProductAlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                Text(holdLabel(draft))
                Slider(
                    value = draft.toFloat(),
                    onValueChange = { draft = (it / 10).roundToInt() * 10 },
                    valueRange = 0f..KeyboardPreferences.MAX_SYMBOL_HOLD_MS.toFloat(),
                    steps = KeyboardPreferences.MAX_SYMBOL_HOLD_MS / 10 - 1,
                    modifier = Modifier.semantics { contentDescription = title; stateDescription = holdLabel(draft) },
                )
                TextButton(onClick = { draft = KeyboardPreferences.DEFAULT_SYMBOL_HOLD_MS }) { Text("По умолчанию") }
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Отмена") } },
        confirmButton = { TextButton(onClick = { save(draft); open = false }) { Text("ОК") } },
    )
}
