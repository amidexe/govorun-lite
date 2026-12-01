package com.govorun.lite.ui.home

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.BookOpenText
import com.adamglin.phosphoricons.regular.CaretRight
import com.govorun.lite.R
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductTokens

@Composable
internal fun DictionaryCard(
    state: DictionarySummaryState,
    onEvent: (HomeEvent) -> Unit,
) {
    com.product.ui.SettingsSection {
        FeedSectionHeader(
            icon = PhosphorIcons.Regular.BookOpenText,
            title = stringResource(R.string.dict_title),
            trailingText = dictionaryStatusLabel(state),
            onToggle = { onEvent(HomeEvent.OpenDictionary) },
        ) {
            NavigationIcon(PhosphorIcons.Regular.CaretRight)
        }
    }
}

@Composable
private fun NavigationIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(ProductTokens.Size.ActiveIcon),
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
            alpha = ProductTokens.Alpha.MutedIcon,
        ),
    )
}
