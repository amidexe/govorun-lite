package com.govorun.lite.ui.home

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.icu.text.BreakIterator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CaretDown
import com.adamglin.phosphoricons.regular.CaretUp
import com.adamglin.phosphoricons.regular.Check
import com.adamglin.phosphoricons.regular.Copy
import com.adamglin.phosphoricons.regular.Quotes
import kotlinx.coroutines.delay
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductTokens
import com.product.ui.SettingsInfoRow
import com.product.ui.SettingsSection

@Composable
private fun rememberDictationDisclosure(text: String, original: String?): androidx.compose.runtime.MutableState<Boolean> {
    val disclosure = remember(text, original) { mutableStateOf(false) }
    LifecycleResumeEffect(disclosure) {
        onPauseOrDispose { disclosure.value = false }
    }
    return disclosure
}

@Composable
internal fun RecentDictation(text: String, original: String?, settingsLayout: Boolean = true) {
    var expanded by rememberDictationDisclosure(text, original)
    val title = "Недавняя запись"
    val icon = PhosphorIcons.Regular.Quotes
    val toggle = { expanded = !expanded }
    SettingsSection {
        if (settingsLayout) {
            Box(Modifier.clickable(role = Role.Button, onClick = toggle)) {
                SettingsInfoRow(icon = icon, title = title) {
                    Icon(if (expanded) PhosphorIcons.Regular.CaretUp else PhosphorIcons.Regular.CaretDown,
                        contentDescription = if (expanded) "Свернуть" else "Развернуть",
                        modifier = Modifier.size(ProductTokens.Size.TopBarActionIcon),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            FeedSectionHeader(title, icon = icon, expanded = expanded, onToggle = toggle)
        }
        if (expanded) {
            TranscriptDivider()
            var resultCut by remember(text) { mutableStateOf(false) }
            var sourceCut by remember(original) { mutableStateOf(false) }
            if (original == null) {
                TranscriptBlock("Распознанный текст", text, "Скопировать", paired = false,
                    onClipped = { resultCut = it })
            } else {
                TranscriptBlock("Улучшенный текст", text, "Скопировать: улучшенный", paired = true,
                    onClipped = { resultCut = it })
                TranscriptDivider()
                TranscriptBlock("Оригинал", original, "Скопировать: оригинал", paired = true,
                    onClipped = { sourceCut = it })
            }
            if (resultCut || sourceCut) DictationLabel(PREVIEW_HINT,
                Modifier.padding(start = ProductTokens.Settings.RowInset, end = ProductTokens.Settings.RowInset,
                    bottom = ProductTokens.Spacing.Section))
        }
    }
}

@Composable
private fun TranscriptDivider() {
    HorizontalDivider(Modifier.padding(horizontal = ProductTokens.Settings.RowInset),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = ProductTokens.Alpha.Divider))
}

@Composable
private fun TranscriptBlock(title: String, text: String, copyDescription: String, paired: Boolean,
    onClipped: (Boolean) -> Unit) {
    val signs = remember(text) { text.characters().toLong().countLabel("знак", "знака", "знаков") }
    val inset = ProductTokens.Settings.RowInset
    Column(Modifier.fillMaxWidth().padding(bottom = ProductTokens.Spacing.Section)) {
        Row(Modifier.fillMaxWidth().padding(start = inset, end = ProductTokens.Spacing.Md),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = ProductTokens.Spacing.Sm),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xxs)) {
                DictationLabel("$title · $signs")
            }
            CopyButton(text, copyDescription)
        }
        DictationExcerpt(text, if (paired) 2 else 4, Modifier.padding(horizontal = inset), onClipped)
    }
}

@Composable
private fun DictationLabel(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The icon button of the home cards; a check mark confirms the copy for a moment. */
@Composable
private fun CopyButton(text: String, description: String) {
    val context = LocalContext.current
    var copied by remember(text) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1_500); copied = false }
    }
    IconButton(onClick = {
        val clip = ClipData.newPlainText("Недавняя запись", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        copied = true
    }) {
        Icon(
            if (copied) PhosphorIcons.Regular.Check else PhosphorIcons.Regular.Copy,
            contentDescription = description,
            modifier = Modifier.size(ProductTokens.Size.TopBarActionIcon),
        )
    }
}

private fun String.characters(): Int {
    val boundaries = BreakIterator.getCharacterInstance().apply { setText(this@characters) }
    var count = 0
    while (boundaries.next() != BreakIterator.DONE) count++
    return count
}

@Composable
private fun DictationExcerpt(text: String, lines: Int, modifier: Modifier, onClipped: (Boolean) -> Unit) {
    val excerpt = remember(text) {
        if (text.length <= EXCERPT_CHARS) text else {
            val boundaries = BreakIterator.getCharacterInstance().apply { setText(text) }
            text.substring(0, boundaries.preceding(EXCERPT_CHARS + 1)) + "…"
        }
    }
    Text(excerpt, modifier = modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
        maxLines = lines, overflow = TextOverflow.Ellipsis,
        onTextLayout = { onClipped(text.length > EXCERPT_CHARS || it.hasVisualOverflow) })
}

private const val EXCERPT_CHARS = 512
private const val PREVIEW_HINT = "Показано начало · копируется весь текст"
