package com.govorun.lite.ui.textedit

import android.view.ViewGroup.LayoutParams
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import com.govorun.lite.R
import com.govorun.lite.network.NetworkRefusal
import com.govorun.lite.ui.noticeText
import com.govorun.lite.ui.design.GovorunTheme
import com.product.ui.ProductModalSheet
import com.product.ui.ProductTextStyleItem
import com.product.ui.ProductTokens
import com.product.ui.productTextStyleMenu

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ManualTextEditPanel(
    session: ManualTextEditSession,
    shared: Boolean,
    close: () -> Unit,
    openNetwork: (NetworkRefusal) -> Unit,
    openSettings: () -> Unit,
) = GovorunTheme {
    if (shared) {
        ProductModalSheet(onDismissRequest = close) {
            val sheetWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { sheetWindow?.isNavigationBarContrastEnforced = false }
            if (session.available && session.eligibleLength && session.shareStyles.isNotEmpty()) {
                SharedTextActions(session, close)
            } else SelectionStyleMenu(session, true, close, openNetwork, openSettings)
        }
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(ProductTokens.Radius.Lg),
        ) {
            EditPanelContent(session, close, openNetwork, openSettings)
        }
    }
}

@Composable
private fun EditPanelContent(
    session: ManualTextEditSession,
    close: () -> Unit,
    openNetwork: (NetworkRefusal) -> Unit,
    openSettings: () -> Unit,
) {
    val preview = session.preview
    if (preview == null && !session.busy) {
        SelectionStyleMenu(session, false, close, openNetwork, openSettings)
        return
    }
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxWidth().heightIn(max = 480.dp)
            .verticalScroll(scroll)
            .padding(horizontal = ProductTokens.Spacing.Section)
            .padding(top = ProductTokens.Spacing.Md, bottom = ProductTokens.Spacing.Section),
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
    ) {
        Text(stringResource(if (preview == null) R.string.manual_edit_title else R.string.manual_edit_result),
            Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
            session.notice?.let { Caption(stringResource(it)) }
            if (preview == null) {
                Caption(stringResource(R.string.manual_edit_processing))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Caption(preview.style.name)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(ProductTokens.Settings.GroupRadius),
                ) {
                    Text(preview.text, Modifier.fillMaxWidth().padding(ProductTokens.Spacing.Section),
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (preview != null) {
            if (session.canReplace) {
                Button(onClick = { if (session.replaceResult()) close() }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.manual_edit_replace))
                }
                TextButton(onClick = { if (session.copyResult()) close() }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.manual_edit_copy))
                }
            } else {
                Button(onClick = { if (session.copyResult()) close() }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.manual_edit_copy))
                }
            }
            TextButton(onClick = session::chooseAgain, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.manual_edit_other_style))
            }
        }
        TextButton(onClick = close, Modifier.fillMaxWidth()) { Text(stringResource(R.string.manual_edit_close)) }
    }
}

@Composable
private fun SelectionStyleMenu(
    session: ManualTextEditSession,
    shared: Boolean,
    close: () -> Unit,
    openNetwork: (NetworkRefusal) -> Unit,
    openSettings: () -> Unit,
) {
    val title = if (shared || session.tooShort) null else stringResource(R.string.manual_edit_title)
    val refusal = session.networkRefusal.takeIf { session.eligibleLength }
    val canChoose = session.eligibleLength && session.available
    val explanation = when {
        session.tooShort -> pluralStringResource(com.product.ui.R.plurals.text_edit_minimum, session.minimum, session.minimum)
        !session.eligibleLength -> stringResource(R.string.manual_edit_too_long, session.maximum)
        refusal != null -> refusal.noticeText(LocalContext.current)
        !session.available -> stringResource(R.string.manual_edit_unavailable)
        shared -> null
        session.usesOwnServer -> stringResource(R.string.manual_edit_send_own)
        else -> stringResource(R.string.manual_edit_send_official)
    }
    val notice = session.notice.takeIf { refusal == null }?.let { stringResource(it) }?.takeUnless { it == explanation }
    val subtitle = listOfNotNull(notice, explanation).joinToString("\n")
    val spelling = stringResource(R.string.manual_edit_spelling)
    val settings = stringResource(R.string.manual_edit_settings)
    val closeLabel = stringResource(R.string.manual_edit_close)
    val colors = MaterialTheme.colorScheme
    key(session, subtitle, canChoose, refusal, colors) {
        AndroidView(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp), factory = { context ->
            val styles = if (canChoose) session.styles.map { style ->
                ProductTextStyleItem(style.name, { session.choose(style) }, detail = spelling.takeIf { !shared && style.fixesErrors })
            } else if (session.eligibleLength) listOf(ProductTextStyleItem(settings, openSettings)) else emptyList()
            val actions = if (shared) styles else styles +
                ProductTextStyleItem(closeLabel, close, separatorBefore = styles.isNotEmpty())
            productTextStyleMenu(
                context, title, subtitle, actions,
                colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(), colors.onSurface.copy(alpha = .12f).toArgb(),
                onSubtitleClick = refusal?.let { { openNetwork(it) } },
            ).apply { layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT) }
        })
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
