package com.govorun.lite.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.govorun.lite.ui.DataSyncDecision
import com.product.ui.productCardColors
import com.product.ui.SettingsSection
import com.product.ui.SettingsSummaryRow
import com.product.ui.ProductDivider
import com.product.ui.ProductModalSheet
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductTokens
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatisticsCard(
    state: StatisticsState,
    syncDecisionPending: Boolean = false,
    onEvent: (HomeEvent) -> Unit = {},
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showSyncDecision by rememberSaveable { mutableStateOf(false) }
    val summary = state.toSummary()

    Card(
        modifier = Modifier.feedCard(),
        shape = RoundedCornerShape(ProductTokens.Radius.Card),
        colors = productCardColors(),
    ) {
        FeedSectionHeader(
            title = "Статистика",
            trailingText = "${summary.weekWords.wordsLabel()} за 7 дней",
            expanded = expanded,
            onToggle = { expanded = !expanded },
        )
        AnimatedVisibility(expanded) {
            Column {
                CompactDivider()
                StatisticsDetails(summary, state.wordHistory)
            }
        }
        if (syncDecisionPending) {
            TextButton(
                onClick = { showSyncDecision = true },
                modifier = Modifier.padding(horizontal = ProductTokens.Spacing.Lg),
            ) { Text("Сохранить данные в аккаунте") }
        }
    }
    StatisticsSyncDecision(syncDecisionPending && showSyncDecision, { showSyncDecision = false }, onEvent)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatisticsSyncDecision(visible: Boolean, onDismiss: () -> Unit, onEvent: (HomeEvent) -> Unit) {
    if (visible) {
        ProductModalSheet(onDismissRequest = { onDismiss() }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(ProductTokens.Spacing.Section)) {
                DataSyncDecision(
                    onMergeLocalData = {
                        onDismiss()
                        onEvent(HomeEvent.MergeAccountData)
                    },
                    onKeepLocalData = {
                        onDismiss()
                        onEvent(HomeEvent.KeepAccountDataLocal)
                    },
                )
            }
        }
    }
}

@Composable
internal fun StatisticsDetails(summary: StatisticsSummary, history: List<Long>) {
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Section)) {
        if (summary.hasWeeklyActivity) WeeklyActivityChart(history)
        SettingsSection("Сводка") {
            SettingsSummaryRow("Сегодня", summary.todayWords.wordsLabel())
            ProductDivider()
            SettingsSummaryRow("За 7 дней", summary.weekWords.wordsLabel(), summary = summary.comparison)
            ProductDivider()
            SettingsSummaryRow("Время речи за 7 дней", summary.weekSpeechSeconds.speechDurationLabel())
        }
        SettingsSection("За всё время") {
            SettingsSummaryRow("Слова", summary.totalWords.wordsLabel())
            ProductDivider()
            SettingsSummaryRow("Время речи", summary.totalSpeechSeconds.speechDurationLabel())
        }
    }
}

@Composable
internal fun WeeklyActivityChart(values: List<Long>, keyboard: List<Long>? = null, today: LocalDate = LocalDate.now()) {
    val recent = values.takeLast(7)
    val voice = List(7 - recent.size) { 0L } + recent
    val keys = keyboard?.takeLast(7).orEmpty()
    val typed = List(7 - keys.size) { 0L } + keys
    val week = voice.zip(typed, Long::plus)
    val hasTyped = typed.any { it > 0 }
    var selected by rememberSaveable(today.toEpochDay()) { mutableStateOf(6) }
    val peak = week.max().coerceAtLeast(1L)
    val locale = Locale.forLanguageTag("ru")
    val shortDay = DateTimeFormatter.ofPattern("EE", locale)
    val fullDay = DateTimeFormatter.ofPattern("EEEE", locale)
    val number = NumberFormat.getIntegerInstance(locale)
    val colors = MaterialTheme.colorScheme
    val barShape = MaterialTheme.shapes.extraLarge

    val selectedDay = today.minusDays((week.lastIndex - selected).toLong())
    SettingsSection("Слова по дням") {
        Column(Modifier.padding(top = ProductTokens.Spacing.Lg)) {
            val label = if (selected == 6) "Сегодня" else selectedDay.format(DateTimeFormatter.ofPattern("d MMMM", locale))
            Text(
                buildAnnotatedString {
                    append(week[selected].wordsLabel(compact = false))
                    withStyle(MaterialTheme.typography.titleSmall.toSpanStyle().copy(color = colors.onSurfaceVariant)) {
                        append("  ·  $label")
                    }
                },
                Modifier.padding(horizontal = ProductTokens.Settings.RowInset),
                style = MaterialTheme.typography.headlineLarge,
                color = colors.onSurface,
            )
            if (hasTyped) {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Settings.RowInset, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
                    ChartLegend("Голосом", voice[selected], colors.primary)
                    ChartLegend("Клавиатура", typed[selected], colors.tertiary)
                }
            }
            Box(Modifier.fillMaxWidth().padding(ProductTokens.Spacing.Section)) {
                Canvas(Modifier.fillMaxWidth().height(112.dp)) {
                    listOf(0f, 0.5f, 1f).forEach { fraction ->
                        val guideY = 0.5.dp.toPx() + (size.height - 1.dp.toPx()) * fraction
                        drawLine(colors.outlineVariant, Offset(0f, guideY), Offset(size.width, guideY), 1.dp.toPx())
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    week.forEachIndexed { index, value ->
                        val isToday = index == week.lastIndex
                        val day = today.minusDays((week.lastIndex - index).toLong())
                        val dayName = if (isToday) "Сегодня" else day.format(fullDay)
                        val barColor = if (hasTyped || index == selected) colors.primary else colors.outline
                        val fraction = (value.toDouble() / peak).toFloat().coerceIn(0f, 1f)

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg),
                            modifier = Modifier.weight(1f).selectable(selected = index == selected, role = Role.Button,
                                onClick = { selected = index }).semantics(mergeDescendants = true) {
                                contentDescription = "$dayName — слов: ${number.format(value)}" + if (hasTyped)
                                    ", голосом: ${number.format(voice[index])}, на клавиатуре: ${number.format(typed[index])}" else ""
                            },
                        ) {
                            Box(
                                contentAlignment = Alignment.BottomCenter,
                                modifier = Modifier
                                    .widthIn(max = 24.dp)
                                    .fillMaxWidth(0.62f)
                                    .height(112.dp),
                            ) {
                                if (value > 0L) {
                                    Column(Modifier.fillMaxWidth().fillMaxHeight(fraction.coerceAtLeast(0.02f)).clip(barShape)) {
                                        if (typed[index] > 0) Box(Modifier.fillMaxWidth().weight(typed[index].toFloat()).background(colors.tertiary))
                                        if (voice[index] > 0) Box(Modifier.fillMaxWidth().weight(voice[index].toFloat()).background(barColor))
                                    }
                                }
                            }
                            Text(
                                day.format(shortDay).removeSuffix(".").lowercase(locale),
                                style = MaterialTheme.typography.labelMedium,
                                textDecoration = if (index == selected) TextDecoration.Underline else null,
                                color = if (index == selected) colors.primary else colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartLegend(title: String, count: Long, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(8.dp).background(color, RoundedCornerShape(50)))
        Text("$title ${NumberFormat.getIntegerInstance(Locale.forLanguageTag("ru")).format(count)}",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
