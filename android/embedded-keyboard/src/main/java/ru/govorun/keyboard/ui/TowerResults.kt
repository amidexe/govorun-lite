// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowClockwise
import com.adamglin.phosphoricons.regular.Trophy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun TowerResults(score: TowerProgress, deck: TowerDeck, onExit: () -> Unit,
                          localOnly: Boolean, pending: Boolean, shared: SharedTower?,
                          again: () -> Unit) {
    var history by rememberSaveable { mutableStateOf(false) }
    val summary = shared?.takeUnless { pending }
    val complete = summary?.open == false
    if (history) {
        TowerScoreboard(score, onBack = { history = false }, play = again)
        return
    }
    BackHandler(onBack = onExit)
    val night = MaterialTheme.colorScheme.surface.luminance() < .32f
    val ink = if (night) snow else navy
    val record = score.cleared > 0 && score.cleared == score.best && score.records.count { it == score.best } == 1
    Surface(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            TowerSky(score.cleared / 20, Modifier.matchParentSize())
            val wide = maxWidth > maxHeight
            val scene: @Composable (Modifier) -> Unit = { TowerFinishScene(score, deck, it) }
            val numbers: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (record) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(PhosphorIcons.Regular.Trophy, null, tint = ink)
                        Text("Личный рекорд!", style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1,
                            autoSize = TextAutoSize.StepBased(14.sp, 24.sp))
                    }
                    Text(towerHeight(score.cleared), style = MaterialTheme.typography.displayLarge,
                        modifier = Modifier.semantics { heading() }, color = ink, fontWeight = FontWeight.Bold,
                        maxLines = 1, autoSize = TextAutoSize.StepBased(24.sp, 62.sp))
                    score.stats.total.wordsPerMinute?.takeIf { score.cleared > 0 }?.let {
                        Text("$it слов/мин", color = ink, style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Medium, maxLines = 1, autoSize = TextAutoSize.StepBased(16.sp, 26.sp))
                    }
                    TowerAccuracy(score.stats, score.cleared, ink)
                    if (summary != null) TowerCommunity(summary, ink, night)
                }
            }
            val actions: @Composable () -> Unit = {
                Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        pending -> Text("Ждём подтверждения отправки…", color = snow,
                            style = MaterialTheme.typography.bodyMedium)
                        localOnly && summary == null -> Text("Тренировка", color = snow,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    TowerAction(if (complete) "Тренироваться ещё" else "Ещё раз", again) {
                        Icon(PhosphorIcons.Regular.ArrowClockwise, null)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        if (score.stats.total.attempts > 0 || score.previous.isNotEmpty()) {
                            TextButton(onClick = { history = true }) { Text("Мои партии", color = snow) }
                        }
                        TextButton(onClick = onExit) { Text("Готово", color = snow) }
                    }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    scene(Modifier.weight(1f).fillMaxHeight())
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                        numbers()
                        actions()
                    }
                }
            } else {
                val height = maxHeight
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    numbers()
                    scene(Modifier.fillMaxWidth().weight(1f).heightIn(min = 132.dp))
                    actions()
                }
            }
        }
    }
}

@Composable
internal fun TowerAccuracy(stats: TowerStats, floors: Int, ink: Color = LocalContentColor.current) {
    val label = stats.accuracyLabel(floors) ?: return
    Text(label, color = ink, style = MaterialTheme.typography.titleMedium,
        maxLines = 1, autoSize = TextAutoSize.StepBased(11.sp, 18.sp))
}

internal fun TowerStats.accuracyLabel(floors: Int): String? {
    val count = cleanWords ?: return null
    val pace = total
    if (pace.solved != floors) return null
    val rounded = pace.copy(firstTry = count).accuracy ?: return null
    val percent = when {
        rounded == 100 && count < pace.attempts -> ">99"
        rounded == 0 && count > 0 -> "<1"
        else -> rounded.toString()
    }
    return "Без ошибок — ${floorNumber(count)} из ${floorNumber(pace.attempts)} ($percent\u00a0%)"
}

@Composable
private fun TowerCommunity(tower: SharedTower, ink: Color, night: Boolean) {
    val total = floorNumber(tower.total)
    val goal = floorNumber(tower.goal)
    val label = if (tower.open) "Построили вместе" else "Этап ${tower.stage} завершён"
    val spoken = if (tower.open) "$label $total из ${towerHeight(tower.goal)}" else label
    Column(
        Modifier.widthIn(max = 340.dp).fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(label, color = ink, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 16.sp))
            Text(if (tower.open) "$total / $goal" else total, color = ink,
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, autoSize = TextAutoSize.StepBased(11.sp, 16.sp))
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(ink.copy(alpha = .16f))) {
            Spacer(Modifier.fillMaxHeight().fillMaxWidth(if (tower.open) tower.fraction else 1f)
                .clip(RoundedCornerShape(50)).background(if (night) gold else navy))
        }
        tower.previous?.let { Text(it, color = ink, style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun floorNumber(n: Int) = n.toString().reversed().chunked(3).joinToString("\u00a0").reversed()

internal fun towerHeight(floors: Int): String {
    val unit = when {
        floors % 100 in 11..14 -> "этажей"
        floors % 10 == 1 -> "этаж"
        floors % 10 in 2..4 -> "этажа"
        else -> "этажей"
    }
    return "${floorNumber(floors)} $unit"
}
