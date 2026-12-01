package com.govorun.lite.ui.benchmark

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Copy
import com.adamglin.phosphoricons.regular.FileText
import com.product.ui.FeedSectionHeader
import com.product.ui.SettingsSection
import com.product.ui.SettingsLinkRow
import com.product.ui.ProductDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.product.ui.ProductTokens

@Composable
internal fun BenchmarkReportBlock(state: BenchmarkUiState, onCopy: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SettingsSection {
        FeedSectionHeader("Технический отчёт", icon = PhosphorIcons.Regular.FileText,
            expanded = expanded, onToggle = { expanded = !expanded })
        if (expanded) {
            ProductDivider()
            SettingsLinkRow(PhosphorIcons.Regular.Copy, "Скопировать отчёт",
                enabled = !state.running && state.report.isNotEmpty(), onClick = onCopy)
            ProductDivider()
            Text(state.report, modifier = Modifier.padding(ProductTokens.Settings.RowInset),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
