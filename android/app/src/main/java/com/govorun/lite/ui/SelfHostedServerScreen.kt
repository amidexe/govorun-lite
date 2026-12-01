package com.govorun.lite.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CheckCircle
import com.adamglin.phosphoricons.regular.Globe
import com.adamglin.phosphoricons.regular.PencilSimple
import com.adamglin.phosphoricons.regular.SlidersHorizontal
import com.adamglin.phosphoricons.regular.WarningCircle
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.stylization.SelfHostedConnection
import com.govorun.lite.stylization.SelfHostedConsent
import com.govorun.lite.stylization.SelfHostedReasoningEffort
import com.govorun.lite.stylization.SelfHostedServerSettings
import com.govorun.lite.stylization.SelfHostedStylePresets
import com.govorun.lite.stylization.StylizationServerPreferences
import com.product.ui.*

internal data class SelfHostedCheckResult(val title: String, val detail: String? = null, val success: Boolean = false)

internal data class SelfHostedConnectionEditor(
    val original: SelfHostedConnection?,
    val name: String = original?.name.orEmpty(),
    val settings: SelfHostedServerSettings = original?.settings ?: SelfHostedServerSettings(),
    val result: SelfHostedCheckResult? = null,
    val checked: SelfHostedServerSettings? = null,
    val testing: Boolean = false,
    val saving: Boolean = false,
) {
    val canSave get() = settings.isComplete && !testing && !saving
}

@Composable
internal fun ProcessingServers(
    connections: List<SelfHostedConnection>,
    selectedId: String?,
    usingServer: Boolean,
    onChoose: (String?) -> Unit,
    onEdit: (String?) -> Unit,
) {
    SettingsSection("Сервер") {
        SettingsRadioRow(title = "Говорун", selected = !usingServer, onClick = { if (usingServer) onChoose(null) })
        connections.forEach { server ->
            ProductDivider()
            val selected = usingServer && server.id == selectedId
            SettingsRadioRow(title = server.title, selected = selected,
                summary = "Разрешите передачу данных".takeIf { selected && !server.settings.hasConsent },
                onClick = { if (!selected || !server.settings.hasConsent) onChoose(server.id) },
                action = { EditAction("Изменить подключение «${server.title}»") { onEdit(server.id) } })
        }
        ProductDivider()
        SettingsLinkRow(title = "Добавить сервер", onClick = { onEdit(null) })
    }
}

@Composable
private fun EditAction(label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(PhosphorIcons.Regular.PencilSimple, label) }
}

@Composable
internal fun SelfHostedConnectionScreen(
    editor: SelfHostedConnectionEditor,
    onName: (String) -> Unit,
    onChange: (SelfHostedServerSettings) -> Unit,
    onCheck: () -> Unit,
    onCancelCheck: () -> Unit,
    onSave: () -> Unit,
    onRemove: () -> Unit,
    onBack: () -> Unit,
    selectAfterSave: Boolean = false,
) {
    val settings = editor.settings
    val busy = editor.testing || editor.saving
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishEditing() {
        focus.clearFocus()
        keyboard?.hide()
    }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    if (confirmRemoval) AlertDialog(
        onDismissRequest = { confirmRemoval = false },
        title = { Text("Удалить сервер?") },
        text = { Text("Адрес и ключ будут удалены с устройства. Ваши промпты сохранятся.") },
        confirmButton = { TextButton(onClick = { confirmRemoval = false; onRemove() }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Отмена") } },
    )
    ProductSettingsScaffold(title = if (editor.original == null) "Новый сервер" else "Подключение", onBack = onBack) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
            LazyColumn(Modifier.weight(1f), contentPadding = productSettingsPadding(),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap)) {
                item {
                    SettingsSection("OpenAI-совместимый API") {
                        Column(Modifier.padding(ProductTokens.Spacing.Section),
                            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
                            OutlinedTextField(editor.name, onName, Modifier.fillMaxWidth(), enabled = !busy,
                                label = { Text("Название") },
                                placeholder = { Text(settings.model.ifBlank { "Название модели" }) }, singleLine = true)
                            OutlinedTextField(settings.endpoint, { onChange(settings.copy(endpoint = it)) },
                                Modifier.fillMaxWidth(), enabled = !busy, label = { Text("Адрес сервера") },
                                placeholder = { Text("https://server.example/v1") }, singleLine = true)
                            OutlinedTextField(settings.model,
                                { onChange(settings.copy(model = it.take(SelfHostedServerSettings.MAX_MODEL_LENGTH))) },
                                Modifier.fillMaxWidth(), enabled = !busy, label = { Text("Модель") }, singleLine = true)
                            OutlinedTextField(settings.apiKey,
                                { onChange(settings.copy(apiKey = it.take(SelfHostedServerSettings.MAX_API_KEY_LENGTH))) },
                                Modifier.fillMaxWidth(), enabled = !busy, label = { Text("API-ключ, если требуется") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                        }
                    }
                }
                item {
                    SettingsSection {
                        FeedSectionHeader("Дополнительно", expanded = advanced, onToggle = { advanced = !advanced })
                        if (advanced) {
                            ProductDivider()
                            ReasoningEffortRow(settings.reasoningEffort,
                                { onChange(settings.copy(reasoningEffort = it)) }, enabled = !busy)
                            ProductDivider()
                            SettingsSwitchRow("Использовать прокси", checked = settings.proxyEnabled,
                                onCheckedChange = { onChange(settings.copy(proxyEnabled = it)) },
                                enabled = !busy, icon = PhosphorIcons.Regular.Globe)
                            if (settings.proxyEnabled) {
                                OutlinedTextField(settings.proxyURL, { onChange(settings.copy(proxyURL = it)) },
                                    Modifier.fillMaxWidth().padding(ProductTokens.Spacing.Section),
                                    enabled = !busy, singleLine = true, label = { Text("Адрес прокси") },
                                    placeholder = { Text("http://host:8080 или socks5://host:1080") })
                            }
                        }
                    }
                }
                item {
                    SettingsSection("Передача данных") {
                        SettingsSwitchRow("Разрешить передачу данных", summary = SelfHostedConsent.NOTICE,
                            checked = settings.hasConsent, enabled = !busy && settings.recipient != null,
                            onCheckedChange = { allowed ->
                                onChange(settings.copy(acceptedRecipient = if (allowed) settings.recipient.orEmpty() else ""))
                            })
                        if (settings.endpoint.trim().startsWith("http://", ignoreCase = true)) {
                            Text("HTTP не шифрует текст и ключ при передаче.",
                                Modifier.padding(ProductTokens.Spacing.Section), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                item {
                    SettingsCells(if (editor.result == null) 1 else 2, title = "Подключение") { index ->
                        val result = editor.result
                        if (index == 0 || result == null) {
                            SettingsLinkRow(PhosphorIcons.Regular.Globe,
                                if (editor.testing) "Отменить проверку" else "Проверить сервер",
                                enabled = editor.testing || (editor.canSave && settings.hasConsent),
                                onClick = { finishEditing(); if (editor.testing) onCancelCheck() else onCheck() })
                        } else {
                            SettingsInfoRow(if (result.success) PhosphorIcons.Regular.CheckCircle else PhosphorIcons.Regular.WarningCircle,
                                result.title, summary = result.detail)
                        }
                    }
                }
                if (editor.original != null) item {
                    SettingsSection {
                        TextButton(onClick = { confirmRemoval = true }, enabled = !busy,
                            modifier = Modifier.padding(horizontal = ProductTokens.Spacing.Section)) {
                            Text("Удалить сервер", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            Button(onClick = { finishEditing(); onSave() }, enabled = editor.canSave && (!selectAfterSave || settings.hasConsent),
                modifier = Modifier.fillMaxWidth().padding(productScreenPadding(top = ProductTokens.Spacing.Sm))) {
                Text(when {
                    editor.saving -> "Сохраняем…"
                    selectAfterSave -> "Сохранить и использовать"
                    else -> "Сохранить"
                })
            }
        }
    }
}

@Composable
internal fun SelfHostedImprovements(
    improvements: List<CustomStylePreset>,
    selectedPrompt: String?,
    hasGeneralPrompt: Boolean,
    keyboard: Boolean = false,
    onSelect: (String?) -> Unit,
    onEdit: (String?) -> Unit,
) {
    val general = StylizationServerPreferences.GENERAL_STYLE
    SettingsSection("Стиль по умолчанию") {
        if (hasGeneralPrompt) {
            SettingsRadioRow(title = "Общий промпт", selected = selectedPrompt == general,
                onClick = { onSelect(general) },
                action = { EditAction("Изменить общий промпт") { onEdit(general) } })
        }
        improvements.forEachIndexed { index, preset ->
            if (hasGeneralPrompt || index > 0) ProductDivider()
            SettingsRadioRow(title = preset.name, selected = selectedPrompt == "custom:${preset.id}",
                onClick = { onSelect(preset.id) },
                action = { EditAction("Изменить промпт «${preset.name}»") { onEdit(preset.id) } })
        }
        if (improvements.size < SelfHostedStylePresets.MAX_PRESETS) {
            if (hasGeneralPrompt || improvements.isNotEmpty()) ProductDivider()
            SettingsLinkRow(title = "Добавить промпт", onClick = { onEdit(null) })
        }
    }
}

@Composable
internal fun ReasoningEffortRow(
    selected: SelfHostedReasoningEffort,
    onSelected: (SelfHostedReasoningEffort) -> Unit,
    enabled: Boolean,
    inheritServer: Boolean = false,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val title = "Уровень размышлений"
    SettingsLinkRow(PhosphorIcons.Regular.SlidersHorizontal, title,
        summary = "Поддержка зависит от модели".takeUnless { inheritServer },
        value = selected.label(inheritServer), enabled = enabled, onClick = { choosing = true })
    if (choosing) ProductChoiceSheet(title, selected, SelfHostedReasoningEffort.entries,
        { it.label(inheritServer) }, onSelected, { choosing = false })
}

private fun SelfHostedReasoningEffort.label(inheritServer: Boolean): String = when (this) {
    SelfHostedReasoningEffort.DEFAULT -> if (inheritServer) "Как на сервере" else "По умолчанию"
    SelfHostedReasoningEffort.NONE -> "Без размышлений"
    SelfHostedReasoningEffort.LOW -> "Низкий"
    SelfHostedReasoningEffort.HIGH -> "Высокий"
}
