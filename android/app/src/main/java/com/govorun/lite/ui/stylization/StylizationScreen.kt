package com.govorun.lite.ui.stylization

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import com.product.ui.ProductAlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.govorun.lite.R
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.model.stylization.EmojiMode
import com.govorun.lite.model.stylization.PunctuationMode
import com.govorun.lite.model.stylization.TextStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.PencilSimple
import com.adamglin.phosphoricons.regular.SlidersHorizontal
import com.govorun.lite.stylization.InlineStylizationConsentCard
import com.govorun.lite.stylization.OfficialStyleLanguages
import com.govorun.lite.stylization.descriptionRes
import com.govorun.lite.stylization.hasInlineStylizationConsent
import com.govorun.lite.stylization.titleRes
import com.govorun.lite.model.stylization.StyleOptions
import com.product.ui.ProductDivider
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsRadioRow
import com.product.ui.SettingsSection
import com.govorun.lite.network.NetworkRefusal
import com.govorun.lite.ui.NetworkStatus
import com.govorun.lite.ui.ProcessingServers
import com.govorun.lite.ui.SelfHostedImprovements
import com.govorun.lite.stylization.SelfHostedConnection
import com.product.ui.productSettingsPadding

internal data class StylizationUiState(
    val configured: Boolean = false,
    val enabled: Boolean = false,
    val canEnable: Boolean = false,
    val selfHosted: Boolean = false,
    val keyboard: Boolean = false,
    val reviewAppRules: Boolean = false,
    val holdPlain: Boolean = true,
    val connections: List<SelfHostedConnection> = emptyList(),
    val activeServerId: String? = null,
    val ownPrompts: List<CustomStylePreset> = emptyList(),
    val selectedOwnPrompt: String? = null,
    val hasGeneralPrompt: Boolean = false,
    val punctuationMode: PunctuationMode = PunctuationMode.NORMAL,
    val emojiMode: EmojiMode = EmojiMode.OFF,
    val profanityFilterEnabled: Boolean = false,
    val selectedStyle: TextStyle = TextStyle.FORMAL,
    val customInstruction: String = "",
    val customStyles: List<CustomStylePreset> = emptyList(),
    val canCreateCustomStyle: Boolean = false,
    val activeCustomStyleId: String? = null,
    val status: String = "",
    val notice: String? = null,
    val signedIn: Boolean = false,
    val hasAccess: Boolean = false,
    val termsAccepted: Boolean = false,
    val processingReady: Boolean = false,
    val processingMessage: String? = null,
    val networkRefusal: NetworkRefusal? = null,
)

@Composable
internal fun StylizationScreen(
    state: StylizationUiState,
    openCustomEditorInitially: Boolean = false,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onEmojiModeChange: (EmojiMode) -> Unit,
    onReducedPunctuationChange: (Boolean) -> Unit,
    onProfanityFilterChange: (Boolean) -> Unit,
    onStyle: (TextStyle) -> Unit,
    onCustomStyle: (String) -> Unit,
    onSaveCustomStyle: (String?, String, String, com.govorun.lite.model.stylization.StyleOptions) -> Unit,
    onDeleteCustomStyle: (String) -> Unit,
    onCustomEditorVisibilityChange: (Boolean) -> Unit,
    onReadTerms: () -> Unit,
    onOpenAccess: () -> Unit,
    onOpenNetwork: (NetworkRefusal) -> Unit = {},
    onAcceptTerms: () -> Unit,
    onEditServer: (String?) -> Unit,
    onChooseServer: (String?) -> Unit,
    onSelectPrompt: (String?) -> Unit,
    onEditPrompt: (String?) -> Unit,
    onDismissNotice: () -> Unit,
    onAutoImprovementExclusions: () -> Unit = {},
    onHoldPlain: (Boolean) -> Unit = {},
) {
    var editedCustomStyleId by rememberSaveable { mutableStateOf<String?>(null) }
    var customEditorVisible by rememberSaveable {
        mutableStateOf(openCustomEditorInitially)
    }
    var optionsVisible by rememberSaveable(state.selectedStyle) { mutableStateOf(false) }
    val canConfigure = state.selfHosted || state.hasAccess && state.termsAccepted
    val showEditor = customEditorVisible && canConfigure && !state.selfHosted
    LaunchedEffect(showEditor) {
        onCustomEditorVisibilityChange(showEditor)
    }
    val settingsScroll = androidx.compose.runtime.key(state.connections.isEmpty(), state.selfHosted) { rememberLazyListState() }
    if (showEditor) {
        CustomStyleEditorScreen(
            preset = state.customStyles.firstOrNull { it.id == editedCustomStyleId },
            onBack = { customEditorVisible = false },
            onSave = { id, name, instruction, options ->
                onSaveCustomStyle(id, name, instruction, options)
                customEditorVisible = false
            },
            onDelete = editedCustomStyleId?.let { id ->
                { onDeleteCustomStyle(id); customEditorVisible = false }
            },
        )
        return
    }
    if (optionsVisible && canConfigure && !state.selfHosted && state.selectedStyle != TextStyle.CUSTOM) {
        androidx.activity.compose.BackHandler { optionsVisible = false }
        ProductSettingsScaffold(title = stringResource(state.selectedStyle.titleRes), onBack = { optionsVisible = false }) { insets ->
            LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = productSettingsPadding()) {
                item {
                    val options = StyleOptions(state.punctuationMode, state.emojiMode.enabled,
                        state.profanityFilterEnabled, state.emojiMode)
                    CustomStyleOptionsEditor(options) { updated ->
                        when {
                            updated.resolvedEmojiMode != options.resolvedEmojiMode -> onEmojiModeChange(updated.resolvedEmojiMode)
                            updated.punctuation != options.punctuation -> onReducedPunctuationChange(updated.punctuation == PunctuationMode.LESS)
                            updated.profanityFilterEnabled != options.profanityFilterEnabled -> onProfanityFilterChange(updated.profanityFilterEnabled)
                        }
                    }
                }
            }
        }
        return
    }
    val consentVisible = hasInlineStylizationConsent()
    ProductSettingsScaffold(
        title = stringResource(R.string.stylization_title),
        onBack = onBack,
    ) { innerPadding ->
        if (consentVisible) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding), contentPadding = productSettingsPadding(),
            ) { item { InlineStylizationConsentCard() } }
        } else LazyColumn(
            state = settingsScroll,
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = productSettingsPadding(),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            if (state.connections.isNotEmpty() || state.selfHosted) item {
                ProcessingServers(state.connections, state.activeServerId, state.selfHosted, onChooseServer, onEditServer)
            }
            if (!canConfigure) {
                item { OnlineAccessCard(state, onOpenAccess, onAcceptTerms, onReadTerms, onOpenNetwork) }
            }
            if (state.selfHosted) item {
                SelfHostedImprovements(state.ownPrompts, state.selectedOwnPrompt, state.hasGeneralPrompt, state.keyboard,
                    onSelectPrompt, onEditPrompt)
            } else if (canConfigure) {
                item {
                    SettingsSection("Стиль по умолчанию") {
                        ProcessingNotice(state, onOpenNetwork)
                        TextStyle.entries.filterNot { it == TextStyle.CUSTOM }.forEachIndexed { index, style ->
                            if (index > 0) ProductDivider()
                            val active = state.selectedStyle == style
                            val title = stringResource(style.titleRes)
                            SettingsRadioRow(
                                title = title, summary = stringResource(style.descriptionRes), selected = active,
                                onClick = { if (!active) onStyle(style) },
                                action = if (active) ({
                                    IconButton(onClick = { optionsVisible = true }) {
                                        Icon(PhosphorIcons.Regular.SlidersHorizontal, "Параметры стиля «$title»")
                                    }
                                }) else null,
                            )
                        }
                    }
                }
                if (state.customStyles.isNotEmpty() || state.canCreateCustomStyle) item {
                    SettingsSection("Свои стили") {
                        state.customStyles.forEachIndexed { index, preset ->
                            if (index > 0) ProductDivider()
                            val active = state.selectedStyle == TextStyle.CUSTOM &&
                                state.activeCustomStyleId == preset.id
                            SettingsRadioRow(title = preset.name, selected = active,
                                onClick = { if (!active) onCustomStyle(preset.id) },
                                action = {
                                    IconButton(onClick = {
                                        editedCustomStyleId = preset.id
                                        customEditorVisible = true
                                    }) { Icon(PhosphorIcons.Regular.PencilSimple, "Изменить стиль «${preset.name}»") }
                                })
                        }
                        if (state.canCreateCustomStyle) {
                            if (state.customStyles.isNotEmpty()) ProductDivider()
                            SettingsLinkRow(title = "Добавить свой стиль", onClick = {
                                editedCustomStyleId = null
                                customEditorVisible = true
                            })
                        }
                    }
                }
            }
            if (canConfigure) item {
                SettingsSection("После диктовки") {
                    com.product.ui.SettingsSwitchRow(title = stringResource(R.string.stylization_automatic),
                        summary = if (state.selfHosted) "После диктовки свой сервер обработает текст по выбранному промпту."
                        else "После диктовки Говорун применит стиль по умолчанию к тексту от " +
                            "${com.govorun.lite.shared.SharedDictationRules.minimumCharacters} до " +
                            "${android.icu.text.NumberFormat.getIntegerInstance(java.util.Locale.forLanguageTag("ru")).format(com.govorun.lite.shared.SharedDictationRules.maximumCharacters)} знаков. " +
                            "Языки — ${OfficialStyleLanguages.description}.",
                        checked = state.enabled,
                        onCheckedChange = onToggle)
                    if (state.enabled) {
                        ProductDivider()
                        com.product.ui.SettingsSwitchRow(title = "При удержании птички не применять улучшение текста",
                            checked = state.holdPlain, onCheckedChange = onHoldPlain)
                    }
                    if (state.enabled || state.reviewAppRules) {
                        ProductDivider()
                        SettingsLinkRow(title = "Правила для приложений",
                            summary = if (state.reviewAppRules) "Проверьте стили для приложений" else null,
                            onClick = onAutoImprovementExclusions)
                    }
                }
            }
            if (!state.selfHosted && state.connections.isEmpty()) item {
                SettingsSection("Дополнительно") {
                    SettingsLinkRow(title = "Добавить свой сервер", onClick = { onEditServer(null) })
                }
            }
            if (!state.selfHosted) item {
                SettingsSection(stringResource(R.string.stylization_privacy_title)) {
                    Column(
                        modifier = Modifier.padding(ProductTokens.Spacing.Section),
                        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm),
                    ) {
                        Text(stringResource(R.string.stylization_privacy_legal),
                            style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.stylization_privacy_body),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ProductDivider()
                    SettingsLinkRow(
                        title = stringResource(R.string.stylization_terms_title),
                        summary = stringResource(R.string.stylization_terms_summary),
                        onClick = onReadTerms,
                    )
                }
            }
        }
    }
    state.notice?.let { notice ->
        ProductAlertDialog(
            onDismissRequest = onDismissNotice,
            title = { Text(stringResource(R.string.stylization_unavailable_title)) },
            text = { Text(notice) },
            confirmButton = {
                TextButton(onClick = onDismissNotice) {
                    Text(stringResource(R.string.stylization_unavailable_close))
                }
            },
        )
    }
}

internal fun emojiModeTitle(mode: EmojiMode): String = when (mode) {
    EmojiMode.OFF -> "Выключены"
    EmojiMode.RESTRAINED -> "Сдержанно"
    EmojiMode.LIVELY -> "Живо"
    EmojiMode.BRIGHT -> "Ярко"
}

internal fun emojiModeSummary(mode: EmojiMode): String = when (mode) {
    EmojiMode.OFF -> "Автоматические эмодзи не добавляются."
    EmojiMode.RESTRAINED -> "Только явно выраженные эмоции: лица и сердца."
    EmojiMode.LIVELY -> "Эмоции, реакции и жесты без тематических картинок."
    EmojiMode.BRIGHT -> "Эмоции и связанные с содержанием тематические значки."
}

internal fun emojiModeOptionLabel(mode: EmojiMode): String = when (mode) {
    EmojiMode.OFF -> "Выключены"
    EmojiMode.RESTRAINED -> "Сдержанно · лица и сердца"
    EmojiMode.LIVELY -> "Живо · эмоции и реакции"
    EmojiMode.BRIGHT -> "Ярко · включая тематические"
}

internal fun showProcessingUnavailable(state: StylizationUiState): Boolean =
    !state.selfHosted && state.hasAccess && state.enabled && state.termsAccepted &&
        !state.processingReady && state.processingMessage != null

@Composable
private fun ProcessingNotice(state: StylizationUiState, onOpenNetwork: (NetworkRefusal) -> Unit) {
    if (showProcessingUnavailable(state)) {
        val refusal = state.networkRefusal
        if (refusal != null) {
            NetworkStatus(refusal, Modifier.padding(horizontal = ProductTokens.Spacing.Section), onOpenNetwork)
        } else {
            Text(
                state.processingMessage ?: stringResource(R.string.stylization_service_temporarily_unavailable),
                modifier = Modifier.padding(ProductTokens.Spacing.Section),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ProductDivider()
    }
}
