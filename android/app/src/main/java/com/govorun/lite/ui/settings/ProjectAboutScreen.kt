package com.govorun.lite.ui.settings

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Laptop
import com.adamglin.phosphoricons.regular.Code
import com.adamglin.phosphoricons.regular.GithubLogo
import com.adamglin.phosphoricons.regular.Gavel
import com.adamglin.phosphoricons.regular.ShieldCheck
import com.adamglin.phosphoricons.regular.Heart
import com.adamglin.phosphoricons.regular.Star
import com.adamglin.phosphoricons.regular.User
import com.govorun.lite.BuildConfig
import com.govorun.lite.R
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
    onBack: () -> Unit,
    onEvent: (SettingsEvent) -> Unit,
) {
    val version = AppBuildIdentity.settingsValue(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    ProductSettingsScaffold(title = stringResource(R.string.about_title), onBack = onBack) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding)
                .verticalScroll(rememberScrollState()).padding(productSettingsPadding()),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
                KeyboardAboutVersionRow(version)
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
                    "GigaAM, Silero VAD и sherpa-onnx" +
                        ", а также AOSP LatinIME и FUTO Swipe.",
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

@Composable
internal fun AboutVersionRow(version: String, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Settings.RowInset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.about_app_name), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.about_version_fmt, version), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}
