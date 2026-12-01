package ru.govorun.keyboard.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.SpeakerHigh
import com.adamglin.phosphoricons.regular.Vibrate
import com.product.ui.SettingsCells
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSwitchRow
import ru.govorun.keyboard.KEY_DICTATION_VIBRATION
import ru.govorun.keyboard.KEY_VIBRATION
import ru.govorun.keyboard.KeyboardVibrationBlock
import ru.govorun.keyboard.R

@Composable
internal fun KeyboardSoundSettings(
    keySound: Boolean,
    keyVibration: Boolean,
    dictationVibration: Boolean,
    vibrationBlock: KeyboardVibrationBlock?,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    val context = LocalContext.current
    SettingsCells(1, title = "Звук") {
        SettingsSwitchRow(
            title = "Звук клавиш",
            summary = "Учитывает звуковой режим Android.",
            checked = keySound,
            onCheckedChange = { value -> save { putBoolean(KeyboardPreferences.SOUND, value) } },
            icon = PhosphorIcons.Regular.SpeakerHigh,
        )
    }
    SettingsCells(3, title = "Вибрация") { index ->
        when (index) {
            0 -> SettingsSwitchRow(
                title = "Вибрация птички",
                summary = "Подтверждает начало записи при нажатии или удержании.",
                checked = dictationVibration,
                onCheckedChange = { value -> save { putBoolean(KEY_DICTATION_VIBRATION, value) } },
                icon = PhosphorIcons.Regular.Vibrate,
            )
            1 -> SettingsSwitchRow(
                title = "Вибрация клавиш",
                checked = keyVibration,
                onCheckedChange = { value -> save { putInt(KEY_VIBRATION, if (value) 12 else 0) } },
                icon = PhosphorIcons.Regular.Vibrate,
            )
            else -> SettingsLinkRow(
                title = "Настройки вибрации Android",
                summary = when (vibrationBlock) {
                    KeyboardVibrationBlock.DEVICE -> stringResource(R.string.keyboard_vibration_device_off)
                    KeyboardVibrationBlock.KEYS -> stringResource(R.string.keyboard_vibration_keys_off)
                    null -> null
                },
                icon = PhosphorIcons.Regular.Vibrate,
                onClick = { context.openVibrationSettings() },
            )
        }
    }
}

private fun Context.openVibrationSettings() {
    // Pixel Settings chooses the keyboard control or the master switch when vibration is off.
    val keyboard = Intent("android.settings.KEYBOARD_VIBRATION_SETTINGS").setPackage("com.android.settings")
    val sound = Intent(Settings.ACTION_SOUND_SETTINGS).apply {
        val key = ":settings:fragment_args_key"
        putExtra(key, "vibration_and_haptics")
        putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, "vibration_and_haptics") })
    }
    for (intent in listOf(keyboard, sound)) {
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    Toast.makeText(this, R.string.keyboard_vibration_settings_unavailable, Toast.LENGTH_LONG).show()
}
