// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductDivider
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.SettingsSwitchRow
import ru.govorun.keyboard.R

@Composable
internal fun group(title: String, content: @Composable () -> Unit) = SettingsSection(title, content)

@Composable
internal fun divider() = ProductDivider()

@Composable
internal fun row(title: String, summary: String? = null, action: () -> Unit) =
    SettingsLinkRow(title = title, summary = summary, onClick = action)

@Composable
internal fun toggle(title: String, checked: Boolean, summary: String? = null, change: (Boolean) -> Unit) =
    SettingsSwitchRow(title = title, summary = summary, checked = checked, onCheckedChange = change)

/** Keep beta options in their usual section. Switch to toggle when the option graduates. */
@Composable
internal fun betaToggle(title: String, checked: Boolean, summary: String, change: (Boolean) -> Unit) =
    toggle(title, checked, stringResource(R.string.keyboard_beta_summary, summary), change)

@Composable
internal fun choices(title: String, items: List<String>, selected: Int, onDismiss: () -> Unit, choose: (Int) -> Unit) {
    ProductChoiceSheet(
        title = title,
        selected = selected,
        options = items.indices.toList(),
        optionLabel = items::get,
        onSelected = choose,
        onDismissRequest = onDismiss,
    )
}
