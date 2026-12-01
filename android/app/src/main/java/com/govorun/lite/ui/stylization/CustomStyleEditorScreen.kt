package com.govorun.lite.ui.stylization

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.govorun.lite.R
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.model.stylization.EmojiMode
import com.govorun.lite.model.stylization.PunctuationMode
import com.govorun.lite.model.stylization.StyleOptions
import com.govorun.lite.stylization.CustomStylePolicy
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.productScreenPadding

@Composable
internal fun CustomStyleEditorScreen(
    preset: CustomStylePreset?,
    onBack: () -> Unit,
    onSave: (String?, String, String, StyleOptions) -> Unit,
    onDelete: (() -> Unit)?,
    showOptions: Boolean = true,
    title: String = stringResource(R.string.stylization_custom_editor_title),
    unlimitedInstruction: Boolean = false,
    hideName: Boolean = false,
    busy: Boolean = false,
    error: String? = null,
    extraOptions: (@Composable () -> Unit)? = null,
) {
    var name by rememberSaveable(preset?.id) { mutableStateOf(preset?.name.orEmpty()) }
    var instruction by rememberSaveable(preset?.id) { mutableStateOf(preset?.instruction.orEmpty()) }
    var emoji by rememberSaveable(preset?.id) { mutableStateOf(preset?.resolvedEmojiMode ?: EmojiMode.OFF) }
    var punctuation by rememberSaveable(preset?.id) { mutableStateOf(preset?.punctuationMode ?: PunctuationMode.NORMAL) }
    var profanity by rememberSaveable(preset?.id) { mutableStateOf(preset?.profanityFilterEnabled ?: false) }
    val options = StyleOptions(punctuation, emoji.enabled, profanity, emoji)
    val normalized = if (unlimitedInstruction) instruction.trim() else CustomStylePolicy.normalize(instruction)
    val validRule = if (unlimitedInstruction) normalized.length >= 3 else CustomStylePolicy.isValid(normalized)
    val invalidRule = !unlimitedInstruction && normalized.isNotEmpty() && !validRule
    BackHandler { if (!busy) onBack() }
    ProductSettingsScaffold(title = title, onBack = { if (!busy) onBack() }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding().testTag("custom-style-editor")) {
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(productScreenPadding()),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
            ) {
                if (!unlimitedInstruction) Text(
                    stringResource(R.string.stylization_custom_editor_help),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!hideName) OutlinedTextField(
                    value = name,
                    onValueChange = { name = CustomStylePolicy.input(it, "name") },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Название кнопки") },
                    enabled = !busy,
                    singleLine = true,
                )
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = if (unlimitedInstruction) it else CustomStylePolicy.input(it) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("Что сделать с текстом") },
                    placeholder = { Text(stringResource(R.string.stylization_custom_rule_hint)) },
                    supportingText = {
                        Text(when {
                            unlimitedInstruction -> "${instruction.length} символов"
                            invalidRule -> stringResource(R.string.stylization_custom_rule_invalid)
                            else -> "${CustomStylePolicy.characters(instruction)}/${CustomStylePolicy.MAX_INSTRUCTION_CHARS}"
                        })
                    },
                    isError = invalidRule,
                    minLines = 3,
                    maxLines = 5,
                )
                if (showOptions) CustomStyleOptionsEditor(options) {
                    emoji = it.resolvedEmojiMode
                    punctuation = it.punctuation
                    profanity = it.profanityFilterEnabled
                }
                extraOptions?.invoke()
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (onDelete != null) {
                    TextButton(onClick = onDelete, enabled = !busy) {
                        Text("Удалить", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(productScreenPadding(top = ProductTokens.Spacing.Sm)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm, Alignment.End),
            ) {
                TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.stylization_custom_rule_cancel)) }
                Button(
                    onClick = { onSave(preset?.id, name, normalized, options) },
                    enabled = !busy && (hideName || name.isNotBlank()) && validRule,
                ) { Text(if (busy) "Сохраняем…" else stringResource(R.string.stylization_custom_rule_save)) }
            }
        }
    }
}
