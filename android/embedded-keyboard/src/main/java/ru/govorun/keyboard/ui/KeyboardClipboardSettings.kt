// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductDivider
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.SettingsSwitchRow
import kotlinx.coroutines.launch
import ru.govorun.keyboard.EmbeddedVoiceProvider
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.KeyboardClipboardPreferences.Font
import ru.govorun.keyboard.ui.KeyboardClipboardPreferences.Retention

private enum class ClipboardChoice { SIZE, RETENTION, FONT }

@Composable
internal fun KeyboardClipboardSettings(
    context: Context,
    values: KeyboardClipboardPreferences.Values,
    provider: EmbeddedVoiceProvider,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var choice by rememberSaveable { mutableStateOf<ClipboardChoice?>(null) }
    var storageExpanded by rememberSaveable { mutableStateOf(false) }
    var extrasExpanded by rememberSaveable { mutableStateOf(false) }
    var cleanLinks by remember { mutableStateOf<Boolean?>(null) }
    var savingLinkCleaning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(provider) { cleanLinks = provider.readKeyboardLinkCleaning() }
    val sizeTitle = stringResource(R.string.keyboard_clipboard_size_setting)
    val retentionTitle = stringResource(R.string.keyboard_clipboard_retention_setting)
    val fontTitle = stringResource(R.string.keyboard_clipboard_font_setting)
    val sizes = KeyboardClipboardPreferences.sizes
    val retentionLabels = Retention.entries.map { stringResource(it.label) }
    val fontLabels = Font.entries.map { stringResource(it.label) }

    SettingsSection(stringResource(R.string.keyboard_clipboard_paste_settings)) {
        SettingsSwitchRow(
            title = stringResource(R.string.keyboard_quick_paste_setting),
            summary = stringResource(R.string.keyboard_quick_paste_hint),
            checked = values.quickPaste,
            onCheckedChange = { enabled -> save { putBoolean(KeyboardClipboardPreferences.QUICK_PASTE, enabled) } },
        )
        ProductDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.keyboard_clipboard_clean_links),
            summary = stringResource(R.string.keyboard_clipboard_clean_links_summary),
            checked = cleanLinks == true,
            enabled = cleanLinks != null && !savingLinkCleaning,
            onCheckedChange = { enabled ->
                savingLinkCleaning = true
                scope.launch {
                    if (provider.setKeyboardLinkCleaning(enabled)) cleanLinks = enabled
                    else Toast.makeText(context, R.string.keyboard_clipboard_setting_failed, Toast.LENGTH_SHORT).show()
                    savingLinkCleaning = false
                }
            },
        )
    }

    SettingsSection(stringResource(R.string.keyboard_clipboard_history_group)) {
        SettingsSwitchRow(
            title = stringResource(R.string.keyboard_clipboard_history_setting),
            summary = stringResource(R.string.keyboard_clipboard_history_summary),
            checked = values.enabled,
            onCheckedChange = { enabled ->
                if (!enabled) {
                    if (choice != ClipboardChoice.FONT) choice = null
                    storageExpanded = false
                    KeyboardClipboardStorage(context).clear()
                }
                save { putBoolean(CLIPBOARD_HISTORY, enabled) }
            },
        )
        if (values.enabled) {
            ProductDivider()
            FeedSectionHeader(
                title = stringResource(R.string.keyboard_clipboard_storage_settings),
                trailingText = if (storageExpanded) null else stringResource(
                    R.string.keyboard_clipboard_storage_summary, values.size, retentionLabels[values.retention.ordinal],
                ),
                expanded = storageExpanded,
                onToggle = { storageExpanded = !storageExpanded },
            )
            if (storageExpanded) {
                ProductDivider()
                SettingsLinkRow(title = retentionTitle, summary = retentionLabels[values.retention.ordinal],
                    onClick = { choice = ClipboardChoice.RETENTION })
                ProductDivider()
                SettingsLinkRow(title = sizeTitle, summary = values.size.toString(), onClick = { choice = ClipboardChoice.SIZE })
            }
        }
    }

    SettingsSection {
        FeedSectionHeader(
            title = stringResource(R.string.keyboard_clipboard_more_settings),
            expanded = extrasExpanded,
            onToggle = { extrasExpanded = !extrasExpanded },
        )
        if (extrasExpanded) {
            ProductDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.keyboard_clipboard_close_after_paste),
                checked = values.closeAfterPaste,
                onCheckedChange = { enabled -> save { putBoolean(KeyboardClipboardPreferences.CLOSE_AFTER_PASTE, enabled) } },
            )
            ProductDivider()
            SettingsLinkRow(title = fontTitle, summary = fontLabels[values.font.ordinal],
                onClick = { choice = ClipboardChoice.FONT })
        }
    }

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
