package com.govorun.lite.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.UserCircle
import com.product.ui.ProductTokens

@Composable
internal fun HomeAccountAction(account: AccountSummaryState, onClick: () -> Unit) {
    val initial = account.displayName.firstOrNull(Char::isLetter)?.uppercaseChar().takeIf { account.signedIn }
    val label = if (account.signedIn) "Аккаунт" else "Войти в аккаунт"
    val usage = account.dailyStyleUsagePercent
    IconButton(onClick = onClick, modifier = Modifier.semantics {
        contentDescription = label
        if (usage != null) stateDescription = "Использовано $usage% дневного лимита улучшения текста"
    }) {
        if (usage != null) {
            CircularProgressIndicator(
                progress = { usage / 100f },
                modifier = Modifier.size(40.dp).clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeWidth = 2.dp,
                strokeCap = StrokeCap.Butt,
                gapSize = 0.dp,
            )
        }
        if (initial == null) {
            Icon(
                PhosphorIcons.Regular.UserCircle,
                contentDescription = null,
                modifier = Modifier.size(ProductTokens.Size.TopBarActionIcon),
            )
        } else {
            Surface(
                modifier = Modifier.size(32.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(initial.toString(), style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clearAndSetSemantics {})
                }
            }
        }
    }
}
