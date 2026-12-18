package com.govorun.lite.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.govorun.lite.ui.NetworkStatus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Sparkle
import com.adamglin.phosphoricons.regular.Info
import com.adamglin.phosphoricons.regular.SlidersHorizontal
import com.adamglin.phosphoricons.regular.X
import com.govorun.lite.R
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.stylization.StyleBetaNotice
import com.govorun.lite.stylization.titleRes
import com.product.ui.productCardColors
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductTokens
import com.product.ui.SettingsSection
import com.product.ui.SettingsInfoRow
import com.product.ui.SettingsSwitchRow
import kotlinx.coroutines.delay

@Composable
internal fun StylePickerCard(
    offer: StylizationOfferState,
    onEvent: (HomeEvent) -> Unit,
    justEnabled: Boolean = false,
    onlineServicePaused: Boolean = false,
    pausedByOwnServer: Boolean = false,
    onCustomEditor: (String?) -> Unit = {},
) {
    val servicePaused = onlineServicePaused && offer.enabled && !offer.selfHosted && offer.pauseMessage == null
    var showProcessingStatus by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!showProcessingStatus) {
            delay(500)
            showProcessingStatus = true
        }
    }
    val initiallyExpanded = !pausedByOwnServer && !offer.selfHosted &&
        (justEnabled || !offer.enabled || offer.pauseMessage != null)
    val selectedPreset = offer.customStyles.firstOrNull { it.id == offer.activeCustomStyleId }
        .takeIf { offer.selectedStyle == TextStyle.CUSTOM }
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    LaunchedEffect(justEnabled) { if (justEnabled) expanded = true }
    Card(
        modifier = Modifier.feedCard(),
        shape = RoundedCornerShape(ProductTokens.Radius.Card),
        colors = productCardColors(),
    ) {
        Column {
            FeedSectionHeader(
                title = if (offer.selfHosted) "Свой сервер" else stringResource(R.string.stylization_title),
                trailingText = when {
                    pausedByOwnServer -> "Приостановлено"
                    !offer.selfHosted && !offer.enabled -> stringResource(R.string.stylization_automatic_off)
                    !offer.enabled -> stringResource(R.string.main_styles_disabled)
                    offer.selfHosted -> offer.selfHostedStyleTitle
                    else -> (selectedPreset?.name ?: stringResource(offer.selectedStyle.titleRes)) +
                        if (offer.emojiEnabled) " · с эмодзи" else ""
                },
                expanded = expanded,
                onToggle = { expanded = !expanded },
            )
            if (!pausedByOwnServer && offer.networkRefusal != null) {
                NetworkStatus(offer.networkRefusal, Modifier.padding(horizontal = ProductTokens.Spacing.Lg)) {
                    onEvent(HomeEvent.OpenNetwork(it))
                }
            } else if (!pausedByOwnServer) {
                if (showProcessingStatus && servicePaused) {
                    Text("Улучшение текста временно недоступно. Обычная диктовка работает.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ProductTokens.Spacing.Lg, vertical = ProductTokens.Spacing.Sm))
                }
                if (showProcessingStatus && !servicePaused && !offer.processingFailed) offer.processingMessage?.let { message ->
                    Text(message, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ProductTokens.Spacing.Lg, vertical = ProductTokens.Spacing.Sm))
                }
                offer.pauseMessage?.let { message ->
                    Column(modifier = Modifier.padding(ProductTokens.Spacing.Lg)) {
                        // The pause in a headline, then a calm second line: dictation itself keeps working.
                        val lines = message.split('\n', limit = 2)
                        Text(lines[0], style = MaterialTheme.typography.bodyMedium)
                        Text(lines.getOrNull(1) ?: "Диктовка работает как обычно.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { onEvent(HomeEvent.OpenSubscription) }) {
                            Text("Подписка и лимиты")
                        }
                    }
                }
            }
            AnimatedVisibility(expanded) {
                Column {
                    CompactDivider()
                    StyleControls(
                        offer = offer,
                        onEvent = onEvent,
                        pausedByOwnServer = pausedByOwnServer,
                        onAdd = { onCustomEditor(null) },
                        onEdit = { onCustomEditor(it.id) },
                    )
                    if (offer.selfHosted) {
                        StyleCardNote(
                            "При обработке текст отправляется на ваш сервер. Хранение и защита вашей информации зависят от его настроек!",
                        )
                        TextButton(
                            onClick = { onEvent(HomeEvent.DisableOwnServer) },
                            modifier = Modifier.align(Alignment.End).padding(
                                end = ProductTokens.Spacing.Xs,
                                bottom = ProductTokens.Spacing.Xs,
                            ),
                        ) {
                            Text("Отключить свой сервер")
                        }
                    } else if (!pausedByOwnServer) {
                        StyleSettingsAction { onEvent(HomeEvent.OpenStylization) }
                    }
                }
            }
            StyleFailure(offer, servicePaused, onEvent)
        }
    }
}

@Composable
private fun StyleSettingsAction(onOpenSettings: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ProductTokens.Spacing.Xs,
                end = ProductTokens.Spacing.Xs,
                bottom = ProductTokens.Spacing.Xs,
            ),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onOpenSettings) {
            Icon(PhosphorIcons.Regular.SlidersHorizontal, contentDescription = null,
                modifier = Modifier.size(ProductTokens.Size.SlotIcon))
            Spacer(Modifier.width(ProductTokens.Spacing.Sm))
            Text("Настроить улучшение текста")
        }
    }
}

@Composable
private fun StyleCardNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = ProductTokens.Spacing.Section, vertical = ProductTokens.Spacing.Xl))
}

@Composable
private fun StyleControls(
    offer: StylizationOfferState,
    onEvent: (HomeEvent) -> Unit,
    pausedByOwnServer: Boolean,
    onAdd: () -> Unit,
    onEdit: (CustomStylePreset) -> Unit,
) {
    if (pausedByOwnServer) {
        StyleCardNote("Чтобы использовать стили Говоруна, отключите свой сервер.")
        return
    }
    if (!offer.selfHosted) {
        SettingsSwitchRow(
            title = stringResource(R.string.stylization_automatic),
            checked = offer.enabled,
            onCheckedChange = { enabled ->
                onEvent(if (enabled) HomeEvent.EnableStylization else HomeEvent.DisableStylization)
            },
        )
    }
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ProductTokens.Spacing.Section,
                end = ProductTokens.Spacing.Section,
                top = ProductTokens.Spacing.Sm,
            ),
        horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xxs),
    ) {
        if (offer.selfHosted) {
            if (offer.hasOwnGeneralPrompt) FilterChip(
                enabled = offer.canEnableDirectly,
                selected = offer.enabled && offer.activeCustomStyleId == null,
                onClick = { onEvent(HomeEvent.SelectSelfHostedStyle(null)) },
                label = { Text("Общий промпт", style = MaterialTheme.typography.labelMedium) },
                shape = RoundedCornerShape(ProductTokens.Radius.Md),
            )
        } else TextStyle.entries.filterNot { it == TextStyle.CUSTOM }.forEach { style ->
            FilterChip(
                selected = style == offer.selectedStyle,
                onClick = { onEvent(HomeEvent.SelectStyle(style)) },
                label = {
                    Text(
                        stringResource(style.titleRes),
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                shape = RoundedCornerShape(ProductTokens.Radius.Md),
            )
        }
        offer.customStyles.forEach { preset ->
            val selected = offer.activeCustomStyleId == preset.id &&
                (if (offer.selfHosted) offer.enabled else offer.selectedStyle == TextStyle.CUSTOM)
            FilterChip(
                enabled = !offer.selfHosted || offer.canEnableDirectly,
                selected = selected,
                onClick = {
                    if (offer.selfHosted) onEvent(HomeEvent.SelectSelfHostedStyle(preset.id))
                    else if (selected) onEdit(preset)
                    else onEvent(HomeEvent.SelectCustomStyle(preset.id))
                },
                label = { Text(preset.name, style = MaterialTheme.typography.labelMedium) },
                shape = RoundedCornerShape(ProductTokens.Radius.Md),
            )
        }
        if (offer.canCreateCustomStyle) {
            FilterChip(
                selected = false,
                onClick = onAdd,
                label = { Text("+", style = MaterialTheme.typography.labelMedium) },
                shape = RoundedCornerShape(ProductTokens.Radius.Md),
            )
        }
        if (offer.selfHosted) {
            FilterChip(
                selected = !offer.enabled,
                onClick = { onEvent(HomeEvent.DisableSelfHostedStylization) },
                label = {
                    Text(
                        stringResource(R.string.main_styles_disabled),
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                shape = RoundedCornerShape(ProductTokens.Radius.Md),
            )
        }
    }
}

@Composable
internal fun SubscriptionCard(
    offer: StylizationOfferState,
    onEvent: (HomeEvent) -> Unit,
) {
    val title = when {
        offer.termsRequired -> "Обновлены условия"
        !offer.signedIn || offer.starterAvailable -> "Превратите речь в связный текст"
        else -> "Доступ к улучшению текста"
    }
    com.product.ui.SettingsMessageCard(PhosphorIcons.Regular.Sparkle, title) {
        if (!offer.selfHosted) StyleBetaNotice(compact = true)
        if (offer.networkRefusal != null) {
            NetworkStatus(offer.networkRefusal) { onEvent(HomeEvent.OpenNetwork(it)) }
        } else {
            Text(offer.accessLabel, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(enabled = offer.actionEnabled, onClick = { onEvent(offer.accessEvent) },
                modifier = Modifier.align(Alignment.Start)) { Text(offer.actionTitle) }
        }
    }
}

@Composable
internal fun StyleFailure(offer: StylizationOfferState, servicePaused: Boolean, onEvent: (HomeEvent) -> Unit) {
    if (offer.networkRefusal == null && !servicePaused && offer.processingFailed) offer.processingMessage?.let { message ->
        SettingsSection {
            SettingsInfoRow(
                icon = PhosphorIcons.Regular.Info,
                title = "Последняя диктовка — без улучшения",
                summary = message,
                trailing = {
                    IconButton(onClick = { onEvent(HomeEvent.DismissStyleFeedback(offer.processingRevision)) }) {
                        Icon(PhosphorIcons.Regular.X, contentDescription = "Скрыть сообщение",
                            modifier = Modifier.size(ProductTokens.Size.TopBarActionIcon))
                    }
                },
            )
        }
    }
}
