// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsSection
import com.product.ui.productScreenPadding
import ru.govorun.keyboard.editor.keyboardTextEditIcon
import ru.govorun.keyboard.KeyboardEditStyle
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

@Composable
internal fun ChooseKeyboardShortcutStyle(
    choices: List<KeyboardEditStyle>,
    onDismiss: () -> Unit,
    onChoose: (KeyboardEditStyle) -> Unit,
) {
    val official = ImageVector.vectorResource(keyboardTextEditIcon(false))
    val own = ImageVector.vectorResource(keyboardTextEditIcon(true))
    ProductChoiceSheet(
        title = stringResource(R.string.keyboard_shortcut_add),
        selected = null,
        options = choices,
        optionLabel = KeyboardEditStyle::name,
        optionIcon = { if (it.selfHosted) own else official },
        onSelected = onChoose,
        onDismissRequest = onDismiss,
    )
}

@Composable
internal fun KeyboardShortcutEditorScreen(
    shortcut: KeyboardStyleShortcut,
    palette: Palette,
    onBack: () -> Unit,
    onSave: (KeyboardStyleShortcut) -> Unit,
) {
    var icon by rememberSaveable(shortcut.style.id) { mutableStateOf(shortcut.icon) }
    var tone by rememberSaveable(shortcut.style.id) { mutableStateOf(shortcut.tone) }
    BackHandler(onBack = onBack)
    ProductSettingsScaffold(title = shortcut.style.name, onBack = onBack) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(productScreenPadding()),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
            ) {
                Surface(color = Color(palette.background), shape = androidx.compose.foundation.shape.RoundedCornerShape(
                    ProductTokens.Settings.GroupRadius,
                )) {
                    Box(Modifier.fillMaxWidth().padding(ProductTokens.Spacing.Xl), contentAlignment = Alignment.Center) {
                        val drawable = shortcut.copy(icon = icon).drawable
                        Icon(painterResource(drawable), null, Modifier.size(ProductTokens.Size.ActiveIcon),
                            tint = Color(tone.ink(palette)))
                    }
                }
                SettingsSection(stringResource(R.string.keyboard_shortcut_color)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        ShortcutTone.entries.forEach { option ->
                            IconToggleButton(checked = tone == option, onCheckedChange = { tone = option },
                                modifier = Modifier.weight(1f)) {
                                val colors = MaterialTheme.colorScheme
                                Surface(
                                    modifier = Modifier.size(26.dp),
                                    color = Color(option.ink(palette)),
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, if (tone == option) colors.primary else colors.outlineVariant),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(painterResource(R.drawable.ic_done), stringResource(option.label),
                                            Modifier.size(16.dp), tint = if (tone == option) Color(palette.background) else Color.Transparent)
                                    }
                                }
                            }
                        }
                    }
                }
                if (!shortcut.style.selfHosted) {
                    SettingsSection(stringResource(R.string.keyboard_shortcut_icon)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            ShortcutIcon.entries.forEach { option ->
                                IconToggleButton(checked = icon == option, onCheckedChange = { icon = option }) {
                                    val colors = MaterialTheme.colorScheme
                                    Icon(painterResource(option.drawable), stringResource(option.label),
                                        Modifier.size(ProductTokens.Size.ActiveIcon),
                                        tint = if (icon == option) colors.primary else colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            Button(
                onClick = { onSave(shortcut.copy(icon = icon, tone = tone)) },
                modifier = Modifier.fillMaxWidth().padding(productScreenPadding(top = ProductTokens.Spacing.Sm)),
            ) { Text(stringResource(R.string.keyboard_shortcut_save)) }
        }
    }
}
