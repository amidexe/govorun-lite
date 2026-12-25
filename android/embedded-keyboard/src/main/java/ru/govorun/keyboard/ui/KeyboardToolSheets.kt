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
import androidx.compose.ui.platform.LocalConfiguration
import com.product.ui.FeedSectionHeader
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

// Split changes the layout of the full keyboard, not the set of voice panel modes.
internal enum class LandscapePanelChoice(val title: String, val panel: KeyboardPanelMode) {
    FULL("Клавиатура", KeyboardPanelMode.FULL),
    SPLIT("Разделённая клавиатура", KeyboardPanelMode.FULL),
    COMPACT("Голосовая панель внизу", KeyboardPanelMode.COMPACT),
    FLOATING("Плавающая голосовая панель", KeyboardPanelMode.FLOATING);

    companion object {
        fun selected(mode: KeyboardPanelMode, split: Boolean) = when (mode) {
            KeyboardPanelMode.FULL -> if (split) SPLIT else FULL
            KeyboardPanelMode.COMPACT -> COMPACT
            KeyboardPanelMode.FLOATING -> FLOATING
        }
    }
}

internal data class SplitOptions(val portrait: Boolean, val landscape: Boolean, val duplicates: Boolean) {
    companion object {
        fun read(prefs: SharedPreferences) = SplitOptions(
            prefs.getBoolean(KeyboardPreferences.SPLIT_PORTRAIT, false),
            prefs.getBoolean(KeyboardPreferences.SPLIT_LANDSCAPE, false),
            prefs.getBoolean(KeyboardPreferences.SPLIT_DUPLICATES, true),
        )
    }
}

@Composable
internal fun WideKeyboardSettings(
    mode: KeyboardPanelMode, split: SplitOptions, collapse: Boolean, save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val portrait = minOf(configuration.screenWidthDp, configuration.screenHeightDp) >= WIDE_KEYBOARD_DP
    val landscape = maxOf(configuration.screenWidthDp, configuration.screenHeightDp) >= WIDE_KEYBOARD_DP
    val choice = LandscapePanelChoice.selected(mode, landscape && split.landscape)
    val showDuplicates = (portrait && split.portrait) || choice == LandscapePanelChoice.SPLIT
    var expanded by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    FeedSectionHeader("На широком экране", expanded = expanded, onToggle = { expanded = !expanded })
    if (!expanded) return
    val title = "В альбомном режиме"
    val floating = mode == KeyboardPanelMode.FLOATING
    val rows = 1 + listOf(portrait, floating, showDuplicates).count { it }
    SettingsCells(rows) { index ->
        when {
            index == 0 -> row(title, choice.title) { choosing = true }
            floating && index == 1 -> toggle("Сворачивать в птичку", collapse, "Через 4 секунды бездействия") {
                save { putBoolean(FLOATING_AUTO_COLLAPSE, it) }
            }
            showDuplicates && index == rows - 1 -> toggle("Дублировать средние буквы", split.duplicates,
                "На обеих половинах клавиатуры") { save { putBoolean(KeyboardPreferences.SPLIT_DUPLICATES, it) } }
            else -> toggle("Разделять в портретном режиме", split.portrait) {
                save { putBoolean(KeyboardPreferences.SPLIT_PORTRAIT, it) }
            }
        }
    }
    val options = if (landscape) LandscapePanelChoice.entries else LandscapePanelChoice.entries - LandscapePanelChoice.SPLIT
    if (choosing) ProductChoiceSheet(
        title = title, selected = choice, options = options, optionLabel = { it.title },
        onSelected = { selected ->
            save {
                putBoolean(COMPACT_IN_LANDSCAPE, selected.panel != KeyboardPanelMode.FULL)
                if (selected.panel == KeyboardPanelMode.FULL) {
                    putBoolean(KeyboardPreferences.SPLIT_LANDSCAPE, selected == LandscapePanelChoice.SPLIT)
                } else {
                    putBoolean(FLOATING_LANDSCAPE_DOCK, selected.panel == KeyboardPanelMode.FLOATING)
                    remove(LANDSCAPE_DOCK_FLOATING)
                }
            }
        },
        onDismissRequest = { choosing = false },
    )
}
