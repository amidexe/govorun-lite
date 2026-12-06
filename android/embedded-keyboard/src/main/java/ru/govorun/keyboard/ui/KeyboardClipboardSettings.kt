// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductDivider
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.SettingsSwitchRow
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.KeyboardClipboardPreferences.Font
import ru.govorun.keyboard.ui.KeyboardClipboardPreferences.Retention

private enum class ClipboardChoice { SIZE, RETENTION, FONT }

@Composable
internal fun KeyboardClipboardSettings(
    context: Context,
    values: KeyboardClipboardPreferences.Values,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var choice by rememberSaveable { mutableStateOf<ClipboardChoice?>(null) }
    val sizeTitle = stringResource(R.string.keyboard_clipboard_size_setting)
    val retentionTitle = stringResource(R.string.keyboard_clipboard_retention_setting)
    val fontTitle = stringResource(R.string.keyboard_clipboard_font_setting)
    val sizes = KeyboardClipboardPreferences.sizes
    val retentionLabels = Retention.entries.map { stringResource(it.label) }
    val fontLabels = Font.entries.map { stringResource(it.label) }

    SettingsSection(stringResource(R.string.keyboard_clipboard)) {
        SettingsSwitchRow(
            title = stringResource(R.string.keyboard_quick_paste_setting),
            summary = stringResource(R.string.keyboard_quick_paste_hint),
            checked = values.quickPaste,
            onCheckedChange = { enabled -> save { putBoolean(KeyboardClipboardPreferences.QUICK_PASTE, enabled) } },
        )
        ProductDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.keyboard_clipboard_close_after_paste),
            checked = values.closeAfterPaste,
            onCheckedChange = { enabled -> save { putBoolean(KeyboardClipboardPreferences.CLOSE_AFTER_PASTE, enabled) } },
        )
        ProductDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.keyboard_clipboard_history_setting),
            summary = stringResource(R.string.keyboard_clipboard_history_summary),
            checked = values.enabled,
            onCheckedChange = { enabled ->
                if (!enabled) {
                    choice = null
                    KeyboardClipboardStorage(context).clear()
                }
                save { putBoolean(CLIPBOARD_HISTORY, enabled) }
            },
        )
        if (values.enabled) {
            ProductDivider()
            SettingsLinkRow(title = sizeTitle, summary = values.size.toString(), onClick = { choice = ClipboardChoice.SIZE })
            ProductDivider()
            SettingsLinkRow(title = retentionTitle, summary = retentionLabels[values.retention.ordinal],
                onClick = { choice = ClipboardChoice.RETENTION })
            ProductDivider()
            SettingsLinkRow(title = fontTitle, summary = fontLabels[values.font.ordinal],
                onClick = { choice = ClipboardChoice.FONT })
        }
    }

    if (!values.enabled) return
    when (choice) {
        ClipboardChoice.SIZE -> ProductChoiceSheet(sizeTitle, values.size, sizes, Int::toString,
            onSelected = { size -> save { putInt(KeyboardClipboardPreferences.SIZE, size) } },
            onDismissRequest = { choice = null })
        ClipboardChoice.RETENTION -> ProductChoiceSheet(retentionTitle, values.retention, Retention.entries,
            { retentionLabels[it.ordinal] },
            onSelected = { retention -> save { putString(KeyboardClipboardPreferences.RETENTION, retention.name) } },
            onDismissRequest = { choice = null })
        ClipboardChoice.FONT -> ProductChoiceSheet(fontTitle, values.font, Font.entries, { fontLabels[it.ordinal] },
            onSelected = { font -> save { putString(KeyboardClipboardPreferences.FONT, font.name) } },
            onDismissRequest = { choice = null })
        null -> Unit
    }
}
