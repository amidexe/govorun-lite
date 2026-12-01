package com.govorun.lite.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.product.ui.ProductTokens

@Composable
internal fun QuickDictionaryTerm(add: (String) -> Boolean) {
    var input by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(false) }
    fun submit() {
        val term = input.trim()
        if (term.isEmpty()) return
        try {
            val added = add(term)
            message = if (added) "Добавлено в словарь · $term" else "Уже в словаре · $term"
            input = ""
            error = false
        } catch (e: IllegalArgumentException) {
            error = true
            message = when (e.message) {
                "conflictingRule" -> "Для этого текста уже есть другая замена"
                "format" -> "Введите название или правило в формате «исходное = замена»"
                "tooLarge" -> "Словарь слишком велик. Сократите число или длину правил."
                else -> "Не удалось сохранить. Откройте словарь снова и проверьте правила."
            }
        } catch (_: Exception) {
            error = true
            message = "Не удалось сохранить. Откройте словарь снова и проверьте правила."
        }
    }
    Column {
        OutlinedTextField(value = input, onValueChange = { input = it; message = ""; error = false },
            label = { Text("Название или исходное = замена") }, singleLine = true, isError = error,
            modifier = Modifier.fillMaxWidth().testTag("dictionary_quick_term"),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            trailingIcon = {
                TextButton(onClick = ::submit, enabled = input.isNotBlank()) { Text("Добавить") }
            })
        if (message.isNotEmpty()) Text(message,
            modifier = Modifier.padding(start = ProductTokens.Spacing.Md, top = ProductTokens.Spacing.Sm)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

