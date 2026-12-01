package com.govorun.lite.ui.settings

import com.product.ui.ProductAlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.SpeakerHigh

@Composable
internal fun VolumeKeySetting(
    checked: Boolean,
    accessibilityEnabled: Boolean,
    unavailable: Boolean,
    onChange: (Boolean) -> Unit,
    onAccessibility: () -> Unit,
    onRecover: () -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    SettingsSwitchRow(
        title = "Диктовка кнопкой уменьшения громкости",
        summary = if (unavailable) "Удержание сейчас недоступно"
            else if (!accessibilityEnabled) "Удерживайте кнопку, чтобы начать диктовку. Для этого нужны спецвозможности Android."
            else "Удержание запускает диктовку. Короткое нажатие меняет громкость.",
        checked = checked,
        onCheckedChange = { enabled ->
            if (enabled && !accessibilityEnabled) asking = true else onChange(enabled)
        },
        icon = PhosphorIcons.Regular.SpeakerHigh,
    )
    if (unavailable) {
        SettingsDivider()
        VolumeKeyRecoveryRow(accessibilityEnabled, onRecover)
    }
    if (asking) {
        ProductAlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Диктовка кнопкой громкости") },
            text = {
                Text("Включите спецвозможности для Говоруна, чтобы он мог распознавать удержание кнопки уменьшения громкости.")
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    if (accessibilityEnabled) onChange(true) else onAccessibility()
                }) { Text("Открыть спецвозможности") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Отмена") } },
        )
    }
}

@Composable
internal fun VolumeKeyRecoveryRow(serviceEnabled: Boolean, onClick: () -> Unit) {
    SettingsLinkRow(
        title = "Открыть спецвозможности",
        summary = if (serviceEnabled) "Включите службу Говоруна заново, чтобы кнопка заработала."
            else "Включите службу Говоруна, чтобы кнопка заработала.",
        onClick = onClick,
    )
}
