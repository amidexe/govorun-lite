// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.PlusCircle
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductModalSheet
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.SettingsLinkRow
import ru.govorun.keyboard.KeyboardCommand
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToolSheet(
    commands: List<KeyboardCommand>, selfHosted: Boolean, palette: Palette, hasStyles: Boolean,
    onDismiss: () -> Unit, onCommand: (KeyboardCommand) -> Unit, onStyle: () -> Unit,
) {
    ProductModalSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = ProductTokens.Spacing.Section)
                .padding(bottom = ProductTokens.Spacing.Screen),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xl),
        ) {
            Text(stringResource(R.string.keyboard_add_tool), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 8.dp))
            SettingsCells(commands.size + if (hasStyles) 1 else 0) { index ->
                val command = commands.getOrNull(index)
                if (command == null) {
                    SettingsLinkRow(PhosphorIcons.Regular.PlusCircle, stringResource(R.string.keyboard_shortcut_add),
                        onClick = onStyle)
                } else {
                    val add = stringResource(R.string.keyboard_command_add, stringResource(command.label))
                    CommandRow(KeyboardToolbarItem.Command(command, selfHosted), palette,
                        Modifier.clickable(onClickLabel = add) { onCommand(command) }) {
                        Icon(PhosphorIcons.Regular.PlusCircle, null, Modifier.size(21.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun LandscapePanelSetting(
    mode: KeyboardPanelMode, collapse: Boolean, save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    val title = "В альбомном режиме"
    val label: (KeyboardPanelMode) -> String = {
        when (it) {
            KeyboardPanelMode.FULL -> "Клавиатура"
            KeyboardPanelMode.COMPACT -> "Голосовая панель внизу"
            KeyboardPanelMode.FLOATING -> "Плавающая голосовая панель"
        }
    }
    var choosing by rememberSaveable { mutableStateOf(false) }
    SettingsCells(if (mode == KeyboardPanelMode.FLOATING) 2 else 1) { index ->
        if (index == 0) row(title, label(mode)) { choosing = true }
        else toggle("Сворачивать в птичку", collapse, "Через 4 секунды бездействия") { enabled ->
            save { putBoolean(FLOATING_AUTO_COLLAPSE, enabled) }
        }
    }
    if (choosing) ProductChoiceSheet(
        title = title, selected = mode, options = KeyboardPanelMode.entries, optionLabel = label,
        onSelected = { selected ->
            save {
                putBoolean(COMPACT_IN_LANDSCAPE, selected != KeyboardPanelMode.FULL)
                if (selected != KeyboardPanelMode.FULL) {
                    putBoolean(FLOATING_LANDSCAPE_DOCK, selected == KeyboardPanelMode.FLOATING)
                    remove(LANDSCAPE_DOCK_FLOATING)
                }
            }
        },
        onDismissRequest = { choosing = false },
    )
}
