package com.govorun.lite.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import com.product.ui.ProductAlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.govorun.lite.account.BillingPaymentMethod
import com.govorun.lite.account.presentation
import com.product.ui.ProductDivider
import com.product.ui.ProductTokens
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection

@Composable
internal fun SubscriptionPaymentMethodActions(
    method: BillingPaymentMethod?,
    statusAvailable: Boolean,
    working: Boolean,
    onRemove: () -> Unit,
    onRefresh: () -> Unit,
    canRemove: Boolean,
    updating: Boolean = false,
) {
    val card = method?.presentation(statusAvailable)
    val showStatus = card != null || !statusAvailable
    val refresh = !working && !updating && (card?.needsRefresh == true || !statusAvailable)
    val showHint = statusAvailable && method?.state == "none"
    if (!showStatus && !canRemove && !refresh && !showHint) return
    SettingsSection("Способ оплаты") {
        if (showStatus) {
            val text = if (!statusAvailable && !updating) "Не удалось проверить способ оплаты"
                else card?.text ?: "Проверяем способ оплаты…"
            Column(Modifier.padding(ProductTokens.Spacing.Section)) {
                SubscriptionPaymentCard(text, method?.kind)
            }
        }
        if (canRemove) {
            if (showStatus) ProductDivider()
            SettingsLinkRow(
                title = if (method?.kind == "sbp") "Отключить СБП" else "Отвязать карту",
                enabled = !working,
                onClick = onRemove,
            )
        }
        if (refresh) {
            if (showStatus || canRemove) ProductDivider()
            SettingsLinkRow(
                title = if (method?.state == "removal_pending") "Проверить отвязку" else "Проверить статус",
                onClick = onRefresh,
            )
        }
        if (showHint) {
            if (showStatus || canRemove || refresh) ProductDivider()
            Text(
                "При новом подключении подписки можно выбрать способ оплаты.",
                modifier = Modifier.padding(ProductTokens.Spacing.Section),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun RemovePaymentMethodConfirmation(
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ProductAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Отключить способ оплаты и списания?") },
        text = {
            Text("Оплаченный доступ сохранится до конца периода. " +
                "При новом подключении подписки можно выбрать способ оплаты.")
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = enabled) { Text("Отключить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Оставить подключённым") } },
    )
}
