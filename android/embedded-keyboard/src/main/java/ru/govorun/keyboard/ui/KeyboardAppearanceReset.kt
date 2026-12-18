// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.product.ui.ProductAlertDialog
import com.product.ui.ProductTokens

@Composable
internal fun KeyboardAppearanceReset(onReset: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(
        onClick = { confirming = true },
        modifier = Modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Action),
    ) { Text("Сбросить внешний вид") }
    if (confirming) ProductAlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Сбросить внешний вид?") },
        text = { Text("Тема, высота, шрифт и отступы вернутся к исходным настройкам.") },
        confirmButton = {
            TextButton(onClick = {
                onReset()
                confirming = false
            }) { Text("Сбросить") }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Отмена") } },
    )
}
