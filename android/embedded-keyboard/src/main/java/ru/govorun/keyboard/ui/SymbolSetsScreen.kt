// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CheckCircle
import com.adamglin.phosphoricons.regular.DotsThreeVertical
import com.adamglin.phosphoricons.regular.PencilSimple
import com.adamglin.phosphoricons.regular.Trash
import com.product.ui.*

@Composable
internal fun SymbolSetsScreen(
    source: RowConfig,
    selected: String?,
    sets: SymbolSets,
    update: (SymbolSets, String?) -> Unit,
    choose: (RowConfig, String?) -> Unit,
    onBack: () -> Unit,
) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)
    ProductSettingsScaffold(title = "Наборы символов", onBack = onBack) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                .verticalScroll(rememberScrollState()).padding(productScreenPadding()),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            SettingsSection("Мои наборы") {
                if (sets.isEmpty()) Text("Здесь появятся наборы, которые вы сохраните в редакторе ряда.",
                    modifier = Modifier.padding(ProductTokens.Spacing.Section),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                sets.entries.forEachIndexed { index, (label, row) ->
                    if (index > 0) ProductDivider()
                    key(label) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                SetChoice(label, row, selected == label) { choose(row, label) }
                            }
                            SetMenu(label, { renaming = label }, { deleting = label })
                        }
                    }
                }
            }
            SettingsSection("Готовые") {
                symbolPresets.entries.forEachIndexed { index, (label, row) ->
                    if (index > 0) ProductDivider()
                    SetChoice(label, row, selected == null && source == row) { choose(row, null) }
                }
            }
        }
    }
    renaming?.let { old ->
        sets[old]?.let { row ->
            SetNameDialog(sets, row, previous = old, cancel = { renaming = null }) { next, title ->
                update(next, if (selected == old) title else selected)
                renaming = null
            }
        }
    }
    deleting?.let { label ->
        ProductAlertDialog(onDismissRequest = { deleting = null },
            title = { Text("Удалить набор «$label»?") },
            text = { Text("Ряд на клавиатуре останется прежним.") },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
            confirmButton = {
                TextButton(onClick = {
                    update(sets - label, selected?.takeUnless { it == label })
                    deleting = null
                }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            })
    }
}

@Composable
private fun SetChoice(label: String, row: RowConfig, selected: Boolean, click: () -> Unit) {
    Box(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = click)) {
        SettingsInfoRow(title = label, summary = remember(row) { row.preview() }) {
            if (selected) Icon(PhosphorIcons.Regular.CheckCircle, null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(ProductTokens.Settings.LeadingIcon))
        }
    }
}

@Composable
private fun SetMenu(name: String, rename: () -> Unit, delete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(PhosphorIcons.Regular.DotsThreeVertical, "Действия с набором «$name»",
                modifier = Modifier.size(ProductTokens.Settings.LeadingIcon))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Переименовать") },
                leadingIcon = { Icon(PhosphorIcons.Regular.PencilSimple, null) },
                onClick = { open = false; rename() })
            DropdownMenuItem(text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(PhosphorIcons.Regular.Trash, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { open = false; delete() })
        }
    }
}

@Composable
internal fun SetNameDialog(
    sets: SymbolSets,
    row: RowConfig,
    previous: String? = null,
    title: String = if (previous == null) "Новый набор" else "Переименовать набор",
    confirm: String = if (previous == null) "Сохранить" else "Переименовать",
    cancel: () -> Unit,
    save: (SymbolSets, String) -> Unit,
) {
    var input by rememberSaveable(previous, stateSaver = TextFieldValue.Saver) {
        val text = previous.orEmpty()
        mutableStateOf(TextFieldValue(text, TextRange(0, text.length)))
    }
    val name = input.text.trim()
    val change = remember(sets, row, name, previous) { sets.saveAs(row, name, previous) }
    val error = change.error.takeIf { input.text.isNotEmpty() }
    val enabled = change.result != null && name != previous
    val focus = remember { FocusRequester() }
    fun submit() { if (enabled) change.result?.let { save(it, name) } }
    ProductAlertDialog(onDismissRequest = cancel, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
                Text(remember(row) { row.preview() })
                OutlinedTextField(value = input, onValueChange = { input = it },
                    label = { Text("Название набора") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    isError = error != null,
                    supportingText = { Text(error ?: "${name.length}/$MAX_SET_NAME") })
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Отмена") } },
        confirmButton = { TextButton(onClick = ::submit, enabled = enabled) { Text(confirm) } })
    LaunchedEffect(Unit) { focus.requestFocus() }
}

internal fun RowConfig.preview() = rowGlyphs(text)!!.joinToString("  ")
