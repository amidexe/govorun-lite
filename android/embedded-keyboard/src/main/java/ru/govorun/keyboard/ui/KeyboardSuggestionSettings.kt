// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductModalSheet
import com.product.ui.ProductTokens
import ru.govorun.keyboard.suggestions.KEY_SPACE_COMPLETION
import ru.govorun.keyboard.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeyboardSuggestionSettings(
    mode: WordSuggestionMode,
    spaceCompletion: Boolean,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val title = "Подсказки слов"
    val summary = when (mode) {
        WordSuggestionMode.CONTEXT -> "Текущее и следующее слово"
        WordSuggestionMode.CURRENT -> "Только текущее слово"
        WordSuggestionMode.OFF -> "Выключены"
    }
    row(title, summary) { choosing = true }
    if (choosing) ProductModalSheet(onDismissRequest = { choosing = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = ProductTokens.Spacing.Section)
            .padding(bottom = ProductTokens.Spacing.Screen)) {
            group(title) {
                toggle("Подсказывать слова", mode.show) { enabled ->
                    save {
                        WordSuggestionMode.setVisible(this, enabled)
                        if (!enabled) putBoolean(KEY_SPACE_COMPLETION, false)
                    }
                }
                if (mode.show) {
                    divider()
                    toggle("Предлагать следующее слово", mode.nextWord) { enabled ->
                        save { WordSuggestionMode.setNextWord(this, enabled) }
                    }
                    divider()
                    betaToggle(
                        title = stringResource(R.string.keyboard_space_completion),
                        checked = spaceCompletion,
                        summary = stringResource(R.string.keyboard_space_completion_summary),
                        change = { save { putBoolean(KEY_SPACE_COMPLETION, it) } },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SuggestionPositionSetting(dynamic: Boolean, change: (Boolean) -> Unit) {
    var choosingLayout by rememberSaveable { mutableStateOf(false) }
    val layout = "Главная подсказка"
    fun position(flow: Boolean) = if (flow) "Слева" else "По центру"
    row(layout, position(dynamic)) { choosingLayout = true }
    if (choosingLayout) ProductChoiceSheet(
        title = layout,
        options = listOf(false, true),
        selected = dynamic,
        optionLabel = ::position,
        optionDescription = { flow ->
            if (flow) "Слова показаны целиком. Строку можно листать."
            else "Три места для слов. Длинное слово можно прокрутить."
        },
        onSelected = change,
        onDismissRequest = { choosingLayout = false },
    )
}
