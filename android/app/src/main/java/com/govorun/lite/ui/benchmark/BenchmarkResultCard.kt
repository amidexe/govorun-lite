package com.govorun.lite.ui.benchmark

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import com.govorun.lite.R
import com.product.ui.ProductDivider
import com.product.ui.ProductTokens
import com.product.ui.SettingsInfoRow
import com.product.ui.SettingsSection
import com.product.ui.pageBackdrop

@Composable
internal fun BenchmarkResultCard(state: BenchmarkUiState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Box(modifier.fillMaxWidth().background(colors.pageBackdrop)) {
        SettingsSection {
            SettingsInfoRow(
                icon = ImageVector.vectorResource(R.drawable.logo_bird),
                title = stringResource(R.string.benchmark_share_card_brand, state.appVersion),
                summary = stringResource(R.string.benchmark_share_card_subtitle),
            )
            ProductDivider()
            Column(Modifier.padding(ProductTokens.Settings.RowInset),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Section)) {
                    Text(state.speed.orEmpty(), style = type.headlineLarge, color = colors.primary)
                    Text(state.rating ?: stringResource(R.string.benchmark_result_default),
                        style = type.titleMedium, modifier = Modifier.weight(1f))
                }
                Text(speedExplanation(state.speed.orEmpty()), style = type.bodyMedium, color = colors.onSurfaceVariant)
            }
            ProductDivider()
            Column(Modifier.padding(ProductTokens.Settings.RowInset),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Section)) {
                Column {
                    Text(state.device, style = type.titleMedium)
                    Text(listOf(state.system, state.provider).filter(String::isNotBlank).joinToString(" · "),
                        style = type.bodySmall, color = colors.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
                    ResultMetric(stringResource(R.string.benchmark_cold_title), state.coldTime, Modifier.weight(1f))
                    ResultMetric(stringResource(R.string.benchmark_warm_title), state.warmTime, Modifier.weight(1f))
                    ResultMetric(stringResource(R.string.benchmark_long_metric_title), state.longTime, Modifier.weight(1f))
                }
                Text(stringResource(R.string.benchmark_local_only_confirmation),
                    style = type.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ResultMetric(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
