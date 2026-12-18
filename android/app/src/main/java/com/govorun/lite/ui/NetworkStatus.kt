package com.govorun.lite.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CloudSlash
import com.govorun.lite.network.NetworkRefusal
import com.product.ui.ProductTextStyleItem
import com.product.ui.R

@Composable
internal fun NetworkStatus(
    refusal: NetworkRefusal,
    modifier: Modifier = Modifier,
    onOpenNetwork: (NetworkRefusal) -> Unit,
) {
    Row(
        modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { onOpenNetwork(refusal) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(PhosphorIcons.Regular.CloudSlash, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(refusal.noticeMessage), style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun NetworkRefusal.noticeText(context: Context): CharSequence = context.getText(noticeMessage)

private val NetworkRefusal.noticeMessage: Int get() = when (this) {
    NetworkRefusal.OFFLINE -> R.string.network_notice_offline
    NetworkRefusal.ROAMING -> R.string.network_notice_roaming
}
