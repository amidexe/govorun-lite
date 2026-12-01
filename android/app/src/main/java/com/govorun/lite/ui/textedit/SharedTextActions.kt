package com.govorun.lite.ui.textedit

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Ghost
import com.adamglin.phosphoricons.regular.Sparkle
import com.govorun.lite.R
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsRadioRow

@Composable
internal fun SharedTextActions(session: ManualTextEditSession, close: () -> Unit) {
    var selected by remember(session) { mutableStateOf(session.preferredShareStyle()) }
    var expanded by remember(session) { mutableStateOf(false) }
    val preview = session.preview
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val finish by rememberUpdatedState(close)
    LaunchedEffect(session, preview) {
        if (preview != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (session.copyResult()) finish()
        }
    }
    BackHandler(enabled = expanded) { expanded = false }
    Column(Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Spacing.Section)
        .padding(bottom = ProductTokens.Spacing.Section),
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
        if (expanded) {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                SettingsCells(session.shareStyles.size) { index ->
                    val style = session.shareStyles[index]
                    SettingsRadioRow(title = style.name, selected = style == selected, onClick = {
                        expanded = false
                        selected = style
                        session.chooseForClipboard(style)
                    })
                }
            }
        } else {
            SettingsLinkRow(icon = if (selected.selfHosted) PhosphorIcons.Regular.Ghost else PhosphorIcons.Regular.Sparkle, title = selected.name, enabled = !session.busy) {
                expanded = true
            }
            session.notice?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            Button(onClick = {
                if (preview == null) session.chooseForClipboard(selected) else if (session.copyResult()) close()
            }, modifier = Modifier.fillMaxWidth(), enabled = !session.busy) {
                Text(stringResource(when {
                    session.busy -> R.string.manual_edit_processing
                    preview != null -> R.string.manual_edit_copy_return
                    else -> R.string.manual_edit_run_copy
                }))
            }
        }
    }
}
