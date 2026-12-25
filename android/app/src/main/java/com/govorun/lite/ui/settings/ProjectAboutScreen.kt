package com.govorun.lite.ui.settings

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Laptop
import com.adamglin.phosphoricons.regular.Code
import com.adamglin.phosphoricons.regular.Copy
import com.adamglin.phosphoricons.regular.GithubLogo
import com.adamglin.phosphoricons.regular.Gavel
import com.adamglin.phosphoricons.regular.ShieldCheck
import com.adamglin.phosphoricons.regular.Heart
import com.adamglin.phosphoricons.regular.Star
import com.adamglin.phosphoricons.regular.User
import com.govorun.lite.BuildConfig
import com.govorun.lite.R
import com.govorun.lite.model.settings.SettingsChange
import com.govorun.lite.model.settings.BirdClipboardMode
import com.govorun.lite.ui.AppBuildIdentity
import com.govorun.lite.ui.home.KeyboardAboutVersionRow
import com.product.ui.ProductDivider
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsInfoRow
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.productSettingsPadding

@Composable
internal fun ProjectAboutScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onOpenAdditional: () -> Unit,
    onEvent: (SettingsEvent) -> Unit,
) {
    var versionTaps by remember { mutableStateOf(0) }
    var lastVersionTap by remember { mutableStateOf(0L) }
    val version = AppBuildIdentity.settingsValue(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    ProductSettingsScaffold(title = stringResource(R.string.about_title), onBack = onBack) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding)
                .verticalScroll(rememberScrollState()).padding(productSettingsPadding()),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
                CompositionLocalProvider(LocalVersionTap provides {
                    val now = SystemClock.uptimeMillis()
                    versionTaps = if (now - lastVersionTap <= 1200L) versionTaps + 1 else 1
                    lastVersionTap = now
                    if (versionTaps == 7 && !state.storageUnavailable) {
                        if (!state.additionalFeaturesEnabled) onEvent(SettingsEvent.SetAdditionalFeatures(true))
                        onOpenAdditional()
                    }
                }) {
                    KeyboardAboutVersionRow(version)
                }
                Text("Голосовой ввод для Android, macOS и Windows.",
                    Modifier.padding(horizontal = ProductTokens.Settings.RowInset),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingsSection("Ссылки") {
                SettingsLinkRow(PhosphorIcons.Regular.Laptop, "Версии для компьютера",
                    onClick = { onEvent(SettingsEvent.OpenDesktopVersions) })
                ProductDivider()
                SettingsLinkRow(PhosphorIcons.Regular.Star, "Оставить отзыв в RuStore",
                    onClick = { onEvent(SettingsEvent.OpenReview) })
                ProductDivider()
                SettingsLinkRow(
                    PhosphorIcons.Regular.GithubLogo,
                    stringResource(R.string.about_action_github_title),
                    stringResource(R.string.about_action_github_sub),
                    onClick = { onEvent(SettingsEvent.OpenSource) },
                )
                ProductDivider()
                SettingsLinkRow(
                    PhosphorIcons.Regular.Gavel,
                    stringResource(R.string.about_action_licenses_title),
                    stringResource(R.string.about_action_licenses_sub),
                    onClick = { onEvent(SettingsEvent.OpenLicenses) },
                )
                ProductDivider()
                SettingsLinkRow(
                    PhosphorIcons.Regular.ShieldCheck,
                    stringResource(R.string.about_action_privacy_title),
                    stringResource(R.string.about_action_privacy_sub),
                    onClick = { onEvent(SettingsEvent.OpenPrivacy) },
                )
            }
            SettingsSection("Автор и благодарности") {
                SettingsInfoRow(
                    PhosphorIcons.Regular.User,
                    stringResource(R.string.about_author_title),
                    stringResource(R.string.about_author_body),
                )
                ProductDivider()
                SettingsInfoRow(
                    PhosphorIcons.Regular.Heart,
                    stringResource(R.string.about_thanks_title),
                    stringResource(R.string.about_thanks_body),
                )
                ProductDivider()
                SettingsInfoRow(
                    PhosphorIcons.Regular.Code,
                    "Открытые проекты",
                    "GigaAM v4, Silero VAD и sherpa-onnx, а также AOSP LatinIME и FUTO Swipe.",
                )
                ProductDivider()
                SettingsInfoRow(
                    PhosphorIcons.Regular.Heart,
                    "Сообщество",
                    "Спасибо участникам 4PDA и Хабра за обратную связь и помощь в тестировании.",
                )
            }
        }
    }
}

private val LocalVersionTap = compositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun AboutVersionRow(version: String, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Settings.RowInset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.about_app_name), style = MaterialTheme.typography.headlineLarge)
            val onTap = LocalVersionTap.current
            Text(stringResource(R.string.about_version_fmt, version),
                modifier = if (onTap == null) Modifier else Modifier.clickable(onClick = onTap),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}

@Composable
internal fun AdditionalSettings(state: SettingsUiState, onBack: () -> Unit, onEvent: (SettingsEvent) -> Unit) {
    ProductSettingsScaffold(title = stringResource(R.string.additional_settings_title), onBack = onBack) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(productSettingsPadding()),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            Text(
                stringResource(R.string.additional_settings_description),
                modifier = Modifier.padding(horizontal = ProductTokens.Settings.RowInset),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsSection {
                state.legacyBirdOptIn?.let { enabled ->
                    SettingsSwitchRow(
                        stringResource(R.string.additional_legacy_bird),
                        stringResource(R.string.onb_surface_bird_android12_note),
                        checked = enabled,
                        enabled = !state.storageUnavailable,
                        onCheckedChange = { onEvent(SettingsEvent.Change(SettingsChange.SetLegacyBirdOptIn(it))) },
                    )
                    ProductDivider()
                }
                SettingsSwitchRow(
                    stringResource(R.string.additional_volume_double_press),
                    stringResource(if (state.volumeKey) R.string.additional_volume_double_press_summary
                        else R.string.additional_volume_double_press_requires_volume),
                    checked = state.volumeDoublePress,
                    enabled = !state.storageUnavailable && state.volumeKey,
                    onCheckedChange = { onEvent(SettingsEvent.Change(SettingsChange.SetVolumeDoublePress(it))) },
                )
            }
            SettingsSection {
                ChoiceValueRow(
                    title = stringResource(R.string.bird_dictation_result),
                    summary = if (state.birdClipboardMode == BirdClipboardMode.INSERT_AND_COPY)
                        stringResource(R.string.bird_dictation_insert_and_copy_summary) else null,
                    selected = state.birdClipboardMode,
                    choices = listOf(
                        SettingChoice(BirdClipboardMode.INSERT, stringResource(R.string.bird_dictation_insert)),
                        SettingChoice(BirdClipboardMode.INSERT_AND_COPY, stringResource(R.string.bird_dictation_insert_and_copy)),
                        SettingChoice(BirdClipboardMode.COPY_ONLY, stringResource(R.string.bird_dictation_copy_only)),
                    ),
                    icon = PhosphorIcons.Regular.Copy,
                    enabled = !state.storageUnavailable,
                    onSelected = { onEvent(SettingsEvent.Change(SettingsChange.SetBirdClipboardMode(it))) },
                )
                ProductDivider()
                SettingsSwitchRow(
                    title = stringResource(R.string.experiments_regex_title),
                    summary = stringResource(R.string.experiments_regex_summary),
                    checked = state.dictionaryRegexEnabled,
                    enabled = !state.storageUnavailable,
                    onCheckedChange = { onEvent(SettingsEvent.SetDictionaryRegex(it)) },
                )
            }
            SettingsSection {
                SettingsLinkRow(
                    title = stringResource(R.string.additional_disable),
                    enabled = !state.storageUnavailable,
                    onClick = {
                        onEvent(SettingsEvent.SetAdditionalFeatures(false))
                        onBack()
                    },
                )
            }
        }
    }
}
