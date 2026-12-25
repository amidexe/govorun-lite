// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowLeft
import com.adamglin.phosphoricons.regular.Globe
import com.adamglin.phosphoricons.regular.Info
import com.adamglin.phosphoricons.regular.PauseCircle
import com.adamglin.phosphoricons.regular.Play
import com.adamglin.phosphoricons.regular.Question
import com.adamglin.phosphoricons.regular.Trophy
import ru.govorun.keyboard.R

@Composable
private fun TowerStage(
    onBack: (() -> Unit)?,
    title: (@Composable () -> Unit)? = null,
    onHelp: (() -> Unit)? = null,
    stage: Int = 0,
    numbers: @Composable () -> Unit,
    scene: @Composable (Modifier) -> Unit,
    actions: @Composable () -> Unit,
) {
    val ink = if (MaterialTheme.colorScheme.surface.luminance() < .32f) snow else navy
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            TowerSky(stage, Modifier.matchParentSize())
            val height = maxHeight
            val wide = maxWidth > height
            val scrim = Brush.verticalGradient(0f to Color.Transparent, .63f to Color.Transparent,
                .83f to navy.copy(alpha = .80f), 1f to navy)
            Spacer(Modifier.matchParentSize().background(scrim))
            val top: @Composable () -> Unit = {
                if (onBack != null) Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) {
                        Icon(PhosphorIcons.Regular.ArrowLeft, "Назад")
                    }
                    if (title != null) Box(Modifier.padding(horizontal = 52.dp)) { title() }
                    if (onHelp != null) IconButton(onClick = onHelp, modifier = Modifier.align(Alignment.CenterEnd)) {
                        Icon(PhosphorIcons.Regular.Question, "Как играть")
                    }
                }
            }
            val bottom: @Composable () -> Unit = {
                CompositionLocalProvider(LocalContentColor provides snow) {
                    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        actions()
                    }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    scene(Modifier.weight(1f).fillMaxHeight().padding(top = 18.dp))
                    Column(Modifier.weight(1f).fillMaxHeight().background(navy.copy(alpha = .84f))
                        .verticalScroll(rememberScrollState()).heightIn(min = height),
                        verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
                        CompositionLocalProvider(LocalContentColor provides snow) {
                            top()
                            numbers()
                            bottom()
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    CompositionLocalProvider(LocalContentColor provides ink) {
                        top()
                        numbers()
                    }
                    scene(Modifier.fillMaxWidth().weight(1f).heightIn(min = 136.dp))
                    bottom()
                }
            }
        }
    }
}

@Composable
internal fun TowerPause(
    score: TowerProgress,
    sound: Boolean,
    music: Boolean,
    localOnly: Boolean,
    onSound: (Boolean) -> Unit,
    onMusic: (Boolean) -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    scene: @Composable (Modifier) -> Unit,
) {
    TowerStage(onBack = null, stage = score.cleared / 20, numbers = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(PhosphorIcons.Regular.PauseCircle, null)
                Text("Пауза", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            }
            Text(towerHeight(score.cleared), style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Bold,
                maxLines = 1, autoSize = TextAutoSize.StepBased(24.sp, 62.sp))
            val pace = score.stats.total.wordsPerMinute
            Text("Уровень ${score.level}" + if (pace != null) " · $pace слов/мин" else "",
                style = MaterialTheme.typography.titleMedium, maxLines = 1, autoSize = TextAutoSize.StepBased(14.sp, 22.sp))
            if (localOnly) Text("Игра без отправки касаний", style = MaterialTheme.typography.bodyMedium)
        }
    }, scene = scene, actions = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
            SoundChoice("Звук", sound, onSound)
            SoundChoice("Музыка", music, onMusic)
        }
        TowerAction("Продолжить", onResume) { Icon(PhosphorIcons.Regular.Play, null) }
        TextButton(onClick = onFinish, modifier = Modifier.fillMaxWidth()) {
            Text("Завершить игру", color = snow, style = MaterialTheme.typography.titleMedium)
        }
    })
}

@Composable
private fun SoundChoice(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.heightIn(min = 48.dp).toggleable(enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Switch(checked = enabled, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedThumbColor = navy, checkedTrackColor = gold,
            uncheckedThumbColor = snow, uncheckedTrackColor = navy, uncheckedBorderColor = snow.copy(alpha = .7f)))
    }
}

@Composable
private fun TowerLanguageBadge(name: String) {
    // The single course is a label, not a disabled control or an extra step before play.
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "Язык игры — $name" }
            .background(navy, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PhosphorIcons.Regular.Globe, null, Modifier.size(20.dp), tint = gold)
        Text(name, color = snow, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            maxLines = 1, autoSize = TextAutoSize.StepBased(12.sp, 18.sp))
    }
}

@Composable
fun TowerHome(
    action: String,
    busy: Boolean,
    onPlay: () -> Unit,
    onExit: () -> Unit,
    onHelp: () -> Unit,
    onData: () -> Unit,
    onHistory: (() -> Unit)?,
    localOnly: Boolean = false,
    completed: Int? = null,
) {
    TowerStage(onBack = onExit, onHelp = onHelp, title = {
        TowerLanguageBadge(TrainingCatalog.profile.layout.language.nameRu)
    }, numbers = {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.ic_govorun_bird), null, Modifier.size(36.dp))
                Text("Башня слов", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
                    autoSize = TextAutoSize.StepBased(20.sp, 44.sp), maxLines = 1, modifier = Modifier.semantics { heading() })
            }
            Text(
                if (completed == null) "Набирай слова свайпом или по буквам."
                else "Этап $completed завершён",
                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading),
                textAlign = TextAlign.Center,
            )
        }
    }, scene = { bounds ->
        TowerModel(bounds, floors = 0, tallest = 0, selected = true,
            previewText = if (localOnly || completed != null) "Тренируйся свайпом или по буквам"
                else "Каждое слово делает клавиатуру лучше")
    }, actions = {
        if (onHistory != null) {
            TextButton(onClick = onHistory, enabled = !busy) {
                Icon(PhosphorIcons.Regular.Trophy, null, tint = gold, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Мои партии", style = MaterialTheme.typography.titleMedium, color = snow)
            }
        }
        TowerAction(action, onPlay, busy)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = "Данные игры", role = Role.Button, onClick = onData)
            .padding(vertical = 6.dp).semantics { contentDescription = "Данные игры" },
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(PhosphorIcons.Regular.Info, null, Modifier.size(20.dp))
            Text(if (localOnly) "Новые касания не отправляются"
                else "«$action» — согласие на отправку и бессрочное хранение игровых касаний и результатов для улучшения набора.",
                style = MaterialTheme.typography.bodySmall)
        }
    })
}

@Composable
fun TowerHistory(step: Int, saved: String, onExit: () -> Unit) {
    val progress = remember(step, saved) { TowerProgress.restore(saved, step) }
    TowerScoreboard(progress, onBack = onExit, play = null)
}

@Composable
internal fun TowerScoreboard(score: TowerProgress, onBack: () -> Unit, play: (() -> Unit)?) {
    val rounds = remember(score) {
        buildList {
            addAll(score.previous.asReversed().map { it.total })
            if (score.stats.total.attempts > 0 || score.cleared > 0 || isEmpty()) {
                add(score.stats.total.copy(solved = score.cleared))
            }
        }
    }
    var selected by rememberSaveable { mutableIntStateOf(rounds.lastIndex) }
    val index = selected.coerceIn(rounds.indices)
    val round = rounds[index]
    val highest = rounds.maxOf { it.solved }
    val active = !score.over && score.stats.total.attempts > 0
    fun caption(i: Int) = when (val age = rounds.lastIndex - i) {
        0 -> if (active) "Текущая партия" else "Последняя партия"
        1 -> "Предыдущая партия"
        in 2..4 -> "$age партии назад"
        else -> "$age партий назад"
    }
    BackHandler(onBack = onBack)
    TowerStage(onBack = onBack, title = {
        Text("Мои партии", style = MaterialTheme.typography.titleLarge, maxLines = 1,
            autoSize = TextAutoSize.StepBased(14.sp, 24.sp))
    }, numbers = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (score.best > 0) Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(PhosphorIcons.Regular.Trophy, null, Modifier.size(22.dp))
                Text("Рекорд · ${towerHeight(score.best)}", style = MaterialTheme.typography.titleMedium)
            }
            Text(towerHeight(round.solved), style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Bold,
                maxLines = 1, autoSize = TextAutoSize.StepBased(24.sp, 62.sp),
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
            round.wordsPerMinute?.takeIf { round.solved > 0 }?.let {
                Text("$it слов/мин", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium,
                    maxLines = 1, autoSize = TextAutoSize.StepBased(16.sp, 26.sp))
            }
            TowerAccuracy(score.previous.asReversed().getOrElse(index) { score.stats }, round.solved)
        }
    }, scene = { bounds ->
        Row(bounds.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center) {
            rounds.forEachIndexed { i, result ->
                val select = if (rounds.size == 1) Modifier else Modifier
                    .selectable(selected = i == index, role = Role.RadioButton, onClick = { selected = i })
                    .semantics { contentDescription = "${caption(i)}, ${towerHeight(result.solved)}" }
                TowerModel(Modifier.weight(1f).fillMaxHeight().then(select), result.solved, highest, selected = i == index)
            }
        }
    }, actions = {
        if (play != null) TowerAction("Ещё раз", play) else TowerAction("Готово", onBack)
    })
}
