// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.MinusCircle
import com.product.ui.*
import ru.govorun.keyboard.Appearance

@Composable
internal fun SymbolRowSetting(config: RowConfig, open: () -> Unit) {
    ProductDivider()
    SettingsLinkRow(
        title = "Настроить ряд",
        summary = remember(config.text) { config.preview() },
        onClick = open,
    )
}

@Composable
internal fun SymbolRowEditor(
    config: RowConfig,
    landscape: Boolean,
    holdEnabled: Boolean,
    onBack: () -> Unit,
    onSave: (RowConfig, Boolean, SymbolSets?) -> Unit,
) {
    var saved by rememberSaveable { mutableStateOf(config.encode()) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var inLandscape by rememberSaveable { mutableStateOf(landscape) }
    val state = remember(saved) { SymbolRowEditorState(requireNotNull(RowConfig.decode(saved))) }
    val keys = state.keys
    val current = keys.getOrNull(selected)
    val context = LocalContext.current
    val prefs = remember(context) { Appearance.prefs(context) }
    var sets by remember(prefs) { mutableStateOf(prefs.symbolSets(), referentialEqualityPolicy()) }
    var browsing by rememberSaveable { mutableStateOf(false) }
    var original by rememberSaveable { mutableStateOf(config.encode()) }
    val source = remember(original) { requireNotNull(RowConfig.decode(original)) }
    var name by rememberSaveable { mutableStateOf(sets?.nameOf(config)) }
    var switched by rememberSaveable { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<RowDialog?>(null) }
    var pendingRow by rememberSaveable { mutableStateOf("") }
    var pendingName by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val request = remember { FocusRequester() }
    var glyph by rememberSaveable(saved, selected, stateSaver = TextFieldValue.Saver) {
        val text = current.orEmpty()
        mutableStateOf(TextFieldValue(text, TextRange(text.length)))
    }
    var extra by rememberSaveable(saved, selected) { mutableStateOf(state.config.holds[current].orEmpty()) }
    val value = glyph.text
    val draft = remember(state, selected, value, extra) { state.edit(selected, value, extra) }
    val adding = current == null
    val usable = draft != null || adding && value.isEmpty() && extra.isEmpty()
    val shown = remember(draft, keys) { draft?.let { rowGlyphs(it.text) } ?: keys }
    val inherited = remember(value, context) {
        val russian = prefs.savedKeyboardLayout().russian
        symbolVariantsForRow(value, russian)?.rows?.flatten()?.joinToString(" ")
    }
    val count = remember(extra) { if (extra.isEmpty()) 0 else holdGlyphs(extra)?.size }
    val invalidHold = count == null
    val error = when {
        invalidHold -> "До $MAX_HOLD_SYMBOLS разных знаков без пробелов."
        !holdEnabled && draft != null -> "Долгое нажатие выключено в настройках клавиш."
        usable -> null
        value != current && value in keys -> "Этот знак уже есть в ряду."
        else -> "Введите один видимый знак без пробелов."
    }
    fun select(next: RowConfig, index: Int) {
        focus.clearFocus()
        if (saved == next.encode() && index == selected) {
            val text = keys[index]
            glyph = TextFieldValue(text, TextRange(text.length))
            extra = next.holds[text].orEmpty()
        }
        saved = next.encode()
        selected = index
    }
    val library = sets
    val edited = !usable || (draft ?: state.config) != source
    fun update(next: SymbolSets, title: String?) {
        prefs.saveSymbolSets(next)
        sets = prefs.symbolSets()
        name = title
    }
    fun open(row: RowConfig, title: String?) {
        original = row.encode()
        name = title
        switched = row != config
        select(row, 0)
        browsing = false
    }
    if (browsing && library != null) {
        SymbolSetsScreen(source, name, library, update = ::update, choose = { row, title ->
            when {
                row == source && title == name -> browsing = false
                !edited -> open(row, title)
                else -> {
                    pendingRow = row.encode()
                    pendingName = title
                    dialog = RowDialog.SWITCH
                }
            }
        }, onBack = { browsing = false })
        if (dialog == RowDialog.SWITCH) DiscardRowDialog(cancel = { dialog = null; browsing = false }) {
            dialog = null
            open(requireNotNull(RowConfig.decode(pendingRow)), pendingName)
        }
        return
    }
    val plan = remember(library, config, source, name, draft, switched) {
        draft?.let { library?.planApplication(config, source, name, it, switched) }
    }
    fun back() {
        if (edited || inLandscape != landscape) dialog = RowDialog.EXIT else onBack()
    }
    fun applyRow(changed: SymbolSets? = plan?.update?.result) {
        draft?.let { onSave(it, inLandscape, changed) }
    }
    val baseTitle = name ?: symbolPresets.nameOf(source) ?: "Свой ряд"
    BackHandler(onBack = ::back)
    ProductSettingsScaffold(title = "Ряд символов", onBack = ::back) { insets ->
        SymbolEditorLayout(insets, content = {
            SettingsSection {
                SettingsLinkRow(title = "Наборы символов",
                    summary = when {
                        library == null -> "Не удалось прочитать сохранённые наборы."
                        edited -> "$baseTitle · Есть изменения"
                        name != null -> "$baseTitle · Мои наборы"
                        else -> baseTitle
                    },
                    enabled = usable && library != null, onClick = { focus.clearFocus(); browsing = true })
                ProductDivider()
                Column(Modifier.padding(ProductTokens.Spacing.Section)) {
                    SymbolKeys(shown, selected, usable,
                        choose = { index ->
                            if (index != selected) select(draft ?: state.config, index)
                            else request.requestFocus()
                        },
                        move = { from, to ->
                            val next = SymbolRowEditorState(draft ?: state.config).move(from, to)
                            if (next != null) select(next, to)
                        })
                    Text(if (shown.size == MAX_ROW_SYMBOLS) "В ряду $MAX_ROW_SYMBOLS знаков. Чтобы добавить другой, уберите один из них."
                        else "Нажмите на знак, чтобы изменить. Удерживайте и перетаскивайте, чтобы переместить.",
                        modifier = Modifier.padding(top = ProductTokens.Spacing.Xxl),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            SettingsSection {
                Column(Modifier.padding(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Section)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Символ", style = MaterialTheme.typography.labelLarge)
                            OutlinedTextField(
                                value = glyph, onValueChange = { if (it.text.length <= MAX_SYMBOL_TEXT) glyph = it },
                                modifier = Modifier.fillMaxWidth().padding(top = ProductTokens.Spacing.Md)
                                    .semantics { contentDescription = "Символ" }
                                    .focusRequester(request).onFocusChanged {
                                        val end = glyph.text.length
                                        glyph = glyph.copy(selection = if (it.isFocused) TextRange(0, end) else TextRange(end))
                                    },
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                                singleLine = true, isError = !usable && !invalidHold,
                            )
                        }
                        Column(Modifier.weight(2f)) {
                            Text(when (count) {
                                null -> "До $MAX_HOLD_SYMBOLS без повторов"
                                0 -> "По удержанию"
                                else -> "По удержанию  $count/$MAX_HOLD_SYMBOLS"
                            }, style = MaterialTheme.typography.labelLarge,
                                color = if (invalidHold) MaterialTheme.colorScheme.error else LocalContentColor.current)
                            OutlinedTextField(
                                value = extra, onValueChange = { extra = it.withoutSeparators() },
                                modifier = Modifier.fillMaxWidth().padding(top = ProductTokens.Spacing.Md)
                                    .semantics { contentDescription = "По удержанию" },
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                                placeholder = { Text(inherited ?: "Нет", maxLines = 1) },
                                maxLines = 4, isError = invalidHold,
                            )
                        }
                        if (keys.size > 1 || adding) IconButton(
                            modifier = Modifier.padding(top = ProductTokens.Spacing.Screen),
                            onClick = {
                                if (adding) select(state.config, keys.lastIndex)
                                else state.remove(selected)?.let { select(it, selected.coerceAtMost(keys.size - 2)) }
                            },
                        ) {
                            Icon(PhosphorIcons.Regular.MinusCircle, if (adding) "Отменить добавление" else "Убрать $current",
                                modifier = Modifier.size(ProductTokens.Settings.LeadingIcon))
                        }
                    }
                    Text(error ?: "Можно вставить сразу до $MAX_HOLD_SYMBOLS знаков. Первый вводится при отпускании клавиши.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (usable) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = ProductTokens.Spacing.Lg))
                }
            }
            SettingsSection {
                SettingsSwitchRow("Показывать и в альбомном режиме", checked = inLandscape,
                    onCheckedChange = { inLandscape = it })
            }
        }, actions = {
            plan?.update?.error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall) }
            if (library != null && (name == null || edited)) {
                TextButton(onClick = { focus.clearFocus(); dialog = RowDialog.NEW },
                    enabled = draft != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Сохранить как новый набор")
                }
            }
            Button(
                onClick = {
                    if (plan?.offerBackup == true) dialog = RowDialog.REPLACE else applyRow()
                },
                enabled = draft != null && plan?.update?.error == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (plan?.update != null) "Сохранить и применить" else "Применить к клавиатуре") }
        })
        LaunchedEffect(selected, saved) { if (adding) request.requestFocus() }
    }
    val cancel = { dialog = null }
    when (dialog) {
        RowDialog.NEW -> if (draft != null && library != null) {
            SetNameDialog(library, draft, cancel = cancel) { next, title ->
                update(next, title)
                original = draft.encode()
                select(draft, selected)
                dialog = null
            }
        }
        RowDialog.EXIT -> DiscardRowDialog(cancel, onBack)
        RowDialog.REPLACE -> ProductAlertDialog(onDismissRequest = cancel,
            title = { Text("Сохранить прежний ряд?") },
            text = { Text(config.preview() + "\n\nЭтого ряда нет в наборах. После замены он будет потерян.") },
            dismissButton = { TextButton(onClick = { applyRow() }) { Text("Заменить без сохранения") } },
            confirmButton = { TextButton(onClick = { dialog = RowDialog.BACKUP }) { Text("Сохранить как набор") } })
        RowDialog.BACKUP -> if (library != null) {
            SetNameDialog(plan?.update?.result ?: library, config, title = "Прежний ряд",
                confirm = "Сохранить и применить", cancel = cancel) { next, _ -> applyRow(next) }
        }
        else -> Unit
    }
}

@Composable
private fun SymbolEditorLayout(
    insets: PaddingValues,
    content: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
        // Keep room for the input field and its label as well as both actions.
        val inline = maxHeight < ProductTokens.Size.TouchTarget * 4
        Column {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(productScreenPadding()),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
            ) {
                content()
                if (inline) Column(Modifier.fillMaxWidth(), content = actions)
            }
            if (!inline) Column(Modifier.fillMaxWidth().padding(productScreenPadding(top = ProductTokens.Spacing.Sm)),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xs), content = actions)
        }
    }
}

private enum class RowDialog { NEW, SWITCH, EXIT, REPLACE, BACKUP }

@Composable
private fun DiscardRowDialog(cancel: () -> Unit, discard: () -> Unit) {
    ProductAlertDialog(onDismissRequest = cancel, title = { Text("Отменить изменения?") },
        text = { Text("Несохранённые изменения будут потеряны.") },
        dismissButton = { TextButton(onClick = cancel) { Text("Продолжить правку") } },
        confirmButton = { TextButton(onClick = discard) { Text("Отменить изменения") } })
}
