package com.govorun.lite.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import androidx.compose.ui.semantics.*
import com.product.ui.*
import java.text.NumberFormat
import java.util.Locale

private val ru = Locale.forLanguageTag("ru")
private fun number(n: Long) = NumberFormat.getIntegerInstance(ru).format(n)

@Composable
internal fun TodayInputMetric(state: StatisticsState, onOpenStatistics: () -> Unit) {
    val words = (state.dailyVoiceWords().last() + (state.input.days.lastOrNull()?.keys ?: 0L)).wordsLabel(compact = false)
    TextButton(onClick = onOpenStatistics, modifier = Modifier.semantics(mergeDescendants = true) {
        contentDescription = "Статистика. Сегодня: $words"
    }) {
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.clearAndSetSemantics {}) {
            Text(words, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text("сегодня", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun InputStatisticsScreen(state: StatisticsState, back: () -> Unit, sync: (() -> Unit)?) {
    val input = state.input
    val week = input.week
    val voice = state.dailyVoiceWords()
    val speech = state.voiceSecondHistory.takeLast(7).sum()
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    ProductScaffold(title = "Статистика", onBack = back) { inset ->
        Column(Modifier.fillMaxSize().padding(inset).verticalScroll(rememberScrollState())
            .padding(productScreenPadding()), verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Section)) {
            WeeklyActivityChart(voice, input.days.map { it.keys }, input.today)
            SettingsSection("За 7 дней") {
                SettingsSummaryRow("Голосом", voice.sum().wordsLabel(), summary = if (state.hasAccountVoice) "В аккаунте · ${speech.speechDurationLabel()}" else speech.speechDurationLabel())
                ProductDivider()
                val keyboardNote = when {
                    week.characters > 0 -> "Знаков на этом телефоне · ${number(week.characters)}"
                    input.total.keys > 0 -> "На этом телефоне"
                    else -> "Учёт с первого слова на клавиатуре Говоруна"
                }
                SettingsSummaryRow("На клавиатуре", week.keys.wordsLabel(), summary = keyboardNote)
                ProductDivider()
                SettingsSummaryRow("Из них свайпом", week.swipes.wordsLabel(),
                    summary = if (week.millimetres > 0) "Длина свайпов · ${swipeDistance(week.millimetres)}" else null)
            }
            SettingsSection {
                FeedSectionHeader("За всё время", expanded = historyOpen, onToggle = { historyOpen = !historyOpen })
                if (historyOpen) {
                    ProductDivider()
                    SettingsSummaryRow("Продиктовано", state.wordsTotal.wordsLabel())
                    SettingsSummaryRow("Время речи", state.voiceSeconds.speechDurationLabel())
                    SettingsSummaryRow("На клавиатуре этого телефона", input.total.keys.wordsLabel())
                }
            }
            if (sync != null) TextButton(onClick = sync) { Text("Сохранить статистику диктовки в аккаунте") }
        }
    }
}

private fun swipeDistance(mm: Long): String = when {
    mm == 0L -> "0 см"
    mm < 10L -> "< 1 см"
    mm < 1000L -> "≈ " + number(mm / 10) + " см"
    else -> "≈ " + NumberFormat.getNumberInstance(ru).apply { maximumFractionDigits = 1 }.format(mm / 1000.0) + " м"
}
