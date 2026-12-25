package com.govorun.lite.ui.stylization

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Duotone
import com.adamglin.phosphoricons.duotone.FileText
import com.govorun.lite.network.NetworkRefusal
import com.govorun.lite.ui.NetworkStatus
import com.product.ui.ProductDivider
import com.product.ui.ProductTokens
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection

@Composable
internal fun OnlineAccessCard(
    state: StylizationUiState,
    onOpenAccess: () -> Unit,
    onAcceptTerms: () -> Unit,
    onReadTerms: () -> Unit,
    onOpenNetwork: (NetworkRefusal) -> Unit,
) {
    SettingsSection {
        state.networkRefusal?.let { refusal ->
            NetworkStatus(refusal, Modifier.padding(horizontal = ProductTokens.Spacing.Section), onOpenNetwork)
        }
        if (!state.hasAccess) {
            Text(
                if (state.signedIn) "Для улучшения текста нужен доступ к сервису Говоруна."
                else "Говорун убирает повторы и оговорки из диктовки. Войдите, чтобы попробовать.",
                modifier = Modifier.padding(ProductTokens.Spacing.Section),
                style = MaterialTheme.typography.bodyMedium,
            )
            ProductDivider()
            Button(
                onClick = onOpenAccess,
                modifier = Modifier.padding(ProductTokens.Spacing.Section),
            ) { Text(if (state.signedIn) "Получить доступ" else "Войти и попробовать") }
        } else {
            Text(
                "Для улучшения отправляется только готовый распознанный текст. Аудио и данные аккаунта не отправляются.",
                modifier = Modifier.padding(ProductTokens.Spacing.Section),
                style = MaterialTheme.typography.bodyMedium,
            )
            ProductDivider()
            SettingsLinkRow(
                icon = PhosphorIcons.Duotone.FileText,
                title = "Условия и политика",
                summary = "Что передаётся и кто обрабатывает текст",
                onClick = onReadTerms,
            )
            ProductDivider()
            Button(
                onClick = onAcceptTerms,
                modifier = Modifier.padding(ProductTokens.Spacing.Section),
            ) { Text("Принять и включить") }
        }
    }
}
