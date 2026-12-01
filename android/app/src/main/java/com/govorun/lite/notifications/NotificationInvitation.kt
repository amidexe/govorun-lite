package com.govorun.lite.notifications

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.product.ui.SettingsMessageCard
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Bell

@Composable
fun NotificationInvitation(onAllow: () -> Unit, onLater: () -> Unit) {
    SettingsMessageCard(PhosphorIcons.Regular.Bell, "Получать уведомления об обновлениях и акциях?") {
        androidx.compose.foundation.layout.FlowRow {
            TextButton(onClick = onLater) { Text("Не сейчас") }
            TextButton(onClick = onAllow) { Text("Разрешить") }
        }
    }
}
