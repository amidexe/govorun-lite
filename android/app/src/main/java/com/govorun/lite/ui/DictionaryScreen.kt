package com.govorun.lite.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Duotone
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.SquaresFour
import com.adamglin.phosphoricons.duotone.Info
import com.govorun.lite.R
import com.govorun.lite.transcriber.DictionaryRuleEditor
import com.product.ui.ProductDivider
import com.product.ui.ProductLongTextScreen
import com.product.ui.ProductScaffold
import com.product.ui.ProductTokens
import com.product.ui.ProductTopAction
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.SettingsSwitchRow
import com.product.ui.productScreenPadding

@Composable
internal fun DictionaryScreen(
    initialText: String,
    initialSavedText: String = initialText,
    initialEnabled: Boolean,
    initialShowOnHome: Boolean,
    onBack: () -> Unit,
    onEnabled: (Boolean) -> Unit,
    onShowOnHome: (Boolean) -> Unit,
    onSave: (String, String) -> Unit,
    onQuickSave: (String, String) -> Boolean,
    initialPhonetic: Boolean = false,
    onPhonetic: (Boolean) -> Unit = {},
    onAddTile: (() -> Unit)? = null,
    regexEnabled: Boolean = false,
) {
    var value by rememberSaveable { mutableStateOf(initialText) }
    var savedValue by rememberSaveable { mutableStateOf(initialSavedText) }
    var enabled by rememberSaveable { mutableStateOf(initialEnabled) }
    var phonetic by remember(initialPhonetic) { mutableStateOf(initialPhonetic) }
    var showOnHome by rememberSaveable { mutableStateOf(initialShowOnHome) }
    var helpVisible by rememberSaveable { mutableStateOf(false) }
    val dictionaryScroll = rememberLazyListState()
    if (helpVisible) {
        BackHandler { helpVisible = false }
        ProductLongTextScreen(
            title = stringResource(R.string.dict_help_dialog_title),
            body = stringResource(R.string.dict_help_dialog_body),
            bodySectionTitle = null,
            onBack = { helpVisible = false },
        )
        return
    }
    ProductScaffold(
        title = stringResource(R.string.dict_title),
        onBack = onBack,
        actions = listOf(
            ProductTopAction(PhosphorIcons.Duotone.Info, "Как это работает") {
                helpVisible = true
            },
        ),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            LazyColumn(
                state = dictionaryScroll,
                modifier = Modifier.weight(1f),
                contentPadding = productScreenPadding(bottom = ProductTokens.Spacing.Md),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
            ) {
                item {
                    QuickDictionaryTerm { term ->
                        val saved = DictionaryRuleEditor.addTerm(savedValue, term)
                        val draft = if (savedValue == value) saved else DictionaryRuleEditor.addTerm(value, term)
                        if (saved == savedValue && draft == value) return@QuickDictionaryTerm false
                        if (saved != savedValue && !onQuickSave(savedValue, saved)) {
                            error("Dictionary changed or could not be saved")
                        }
                        savedValue = saved
                        value = draft
                        true
                    }
                }
                item {
                    SettingsSection("После распознавания") {
                        SettingsSwitchRow(
                            title = "Применять автозамены",
                            summary = "Исправлять имена, термины и другие указанные слова",
                            checked = enabled,
                            onCheckedChange = {
                                enabled = it
                                onEnabled(it)
                            },
                        )
                        ProductDivider()
                        SettingsSwitchRow(
                            title = "Узнавать названия на латинице по звучанию",
                            summary = "Если в русской диктовке название записалось кириллицей, Говорун попробует подставить написание из вашего словаря.",
                            checked = phonetic,
                            enabled = enabled,
                            onCheckedChange = { phonetic = it; onPhonetic(it) },
                        )
                        ProductDivider()
                        SettingsSwitchRow(
                            title = "Показывать на главном экране",
                            summary = "Быстрый переход к словарю",
                            checked = showOnHome,
                            onCheckedChange = {
                                showOnHome = it
                                onShowOnHome(it)
                            },
                        )
                        if (onAddTile != null) {
                            ProductDivider()
                            SettingsLinkRow(
                                icon = PhosphorIcons.Regular.SquaresFour,
                                title = stringResource(R.string.dict_tile_add),
                                onClick = onAddTile,
                            )
                        }
                        ProductDivider()
                        Text(
                            "После входа правила замен синхронизируются между вашими устройствами.",
                            modifier = Modifier.padding(ProductTokens.Spacing.Section),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item {
                    SettingsSection("Все правила") {
                        if (regexEnabled) Column(
                            Modifier.padding(horizontal = ProductTokens.Spacing.Section),
                            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xs),
                        ) {
                            Text(stringResource(R.string.dict_regex_supported), style = MaterialTheme.typography.bodySmall)
                            SelectionContainer {
                                Text(
                                    stringResource(R.string.experiments_regex_example),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(ProductTokens.Spacing.Section)
                                .testTag("dictionary_editor"),
                            minLines = 6,
                            maxLines = 12,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            label = { Text("Одна замена на строку") },
                        )
                        Button(
                            onClick = { onSave(savedValue, value) },
                            enabled = value != savedValue,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = ProductTokens.Spacing.Section,
                                    end = ProductTokens.Spacing.Section,
                                    bottom = ProductTokens.Spacing.Section,
                                )
                                .testTag("dictionary_save"),
                        ) {
                            Text("Сохранить правила")
                        }
                    }
                }
            }
        }
    }

}
