// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.HandSwipeLeft
import com.product.ui.ProductTokens
import com.product.ui.ProductWizardShell
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.productSettingsPadding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.keyboardPanelGesturesEnabled

internal const val EXAMPLE_WORD = "кот"

internal enum class GestureExample(val title: String, val instruction: String) {
    FOLD("Перейти в компактный режим", "Потяните птичку вниз примерно до второго ряда букв и отпустите. Запись, включённая тапом, продолжится в компактной панели."),
    EXPAND("Вернуть полную клавиатуру", "Нажмите значок клавиатуры или проведите вверх от закреплённой компактной панели в портрете. Удерживайте значок, чтобы выбрать режим."),
    DISCARD("Отменить запись", "На компактной панели нажмите крестик или перетащите птичку к крестику и отпустите."),
    DICTATION("Убрать голосовую вставку", "После записи проведите от птички к центру панели. Чтобы вернуть вставку, нажмите «Вернуть текст»."),
    CURSOR("Переместить курсор", "Удерживайте пробел и ведите палец влево или вправо. Для точной подгонки ведите палец медленнее."),
    SELECT("Выделить текст", "В режиме трекпада коснитесь клавиатуры вторым пальцем. Первым двигайте конец выделения. Если упёрлись в край, оставьте первый палец на месте, переставьте второй и продолжайте им."),
    LANGUAGE("Переключить язык", "Проведите влево или вправо по пробелу без предварительного удержания. Язык сменится, когда вы отпустите палец."),
    DELETE("Удалить слова", "Проведите влево от клавиши удаления. Отпустите палец, чтобы удалить выделенные слова."),
    WORD("Набрать слово свайпом", "Чтобы набрать «$EXAMPLE_WORD», ведите палец от «к» через «о» к «т». Затем отпустите."),
    ;

    val compactRecording get() = this == DISCARD
    val trackpad get() = this == CURSOR || this == SELECT
}

@Composable
internal fun GestureLearningRows(open: () -> Unit) {
    SettingsLinkRow(PhosphorIcons.Regular.HandSwipeLeft, "Как пользоваться жестами", onClick = open)
}

@Composable
internal fun KeyboardGestureExamples(onBack: () -> Unit) {
    val lessons = GestureExample.entries
    val pager = rememberPagerState { lessons.size }
    val scope = rememberCoroutineScope()
    var practice by rememberSaveable { mutableStateOf(false) }
    val previous: () -> Unit = {
        if (practice) practice = false
        else if (pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
        else onBack()
    }
    BackHandler(onBack = previous)
    val last = pager.currentPage == lessons.lastIndex
    ProductWizardShell(
        step = pager.currentPage + 1,
        totalSteps = lessons.size,
        canContinue = !pager.isScrollInProgress,
        continueLabel = if (last) "Готово" else "Далее",
        onBack = previous,
        onContinue = {
            if (last) onBack() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
        },
    ) {
        HorizontalPager(state = pager, userScrollEnabled = !practice, verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxSize()) { page ->
            val lesson = lessons[page]
            val scroll = rememberScrollState()
            LaunchedEffect(practice) { scroll.scrollTo(0) }
            Box(Modifier.fillMaxSize().verticalScroll(scroll).padding(productSettingsPadding()),
                contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 560.dp).semantics { stateDescription = "Жест ${page + 1} из ${lessons.size}" }) {
                    SettingsSection {
                        GestureLesson(lesson, active = page == pager.settledPage,
                            practice = practice && lesson == GestureExample.WORD,
                            togglePractice = { practice = !practice })
                    }
                }
            }
        }
    }
}

@Composable
private fun GestureLesson(lesson: GestureExample, active: Boolean, practice: Boolean, togglePractice: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val progress = remember(lesson, practice) { Animatable(0f) }
    var still by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    LaunchedEffect(lesson, practice, active, lifecycle) {
        if (active && !practice) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                still = !ValueAnimator.areAnimatorsEnabled()
                progress.snapTo(if (still) 1f else 0f)
                if (still) break
                progress.animateTo(1f, tween(if (lesson.compactRecording) 4300 else 3300, easing = LinearEasing))
                delay(1050)
            }
        }
    }
    val stage = remember(lesson, progress, still) { { GestureStage(lesson, progress.value, still) } }
    Column(Modifier.fillMaxWidth().padding(vertical = ProductTokens.Spacing.Screen),
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Section)) {
        Column(Modifier.padding(horizontal = ProductTokens.Settings.RowInset),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
            Text(lesson.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(lesson.instruction, style = MaterialTheme.typography.bodyLarge)
        }
        if (practice) SwipeLessonPractice() else GestureIllustration(lesson, stage,
            Modifier.padding(horizontal = ProductTokens.Settings.RowInset))
        if (lesson == GestureExample.DISCARD) {
            Column(Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Settings.RowInset),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
                Text("На полной клавиатуре нажмите крестик или потяните птичку к центру, пока запись не остановится.",
                    style = MaterialTheme.typography.bodyLarge)
                RecordingHeaderExample()
            }
        }
        val prefs = Appearance.prefs(LocalContext.current)
        val disabledHint = when (lesson) {
            GestureExample.FOLD, GestureExample.EXPAND, GestureExample.DICTATION,
            GestureExample.DISCARD -> if (!prefs.keyboardPanelGesturesEnabled())
                "Сейчас «Жесты панели» выключены." else null
            GestureExample.WORD -> if (!prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true))
                "На вашей клавиатуре набор свайпом выключен. Здесь его можно попробовать." else null
            GestureExample.CURSOR, GestureExample.SELECT -> if (!KeyboardPreferences.spaceCursorEnabled(prefs))
                "Включите «Управление курсором» в разделе «Жесты»." else null
            GestureExample.LANGUAGE -> if (!KeyboardPreferences.spaceLanguageSwipeEnabled(prefs))
                "Включите «Смена языка свайпом» в разделе «Жесты»." else null
            GestureExample.DELETE -> if (!prefs.getBoolean(KeyboardPreferences.GESTURE_DELETE, true))
                "Включите «Удаление слов жестом влево» в разделе «Жесты»." else null
        }
        if (disabledHint != null || lesson == GestureExample.WORD) {
            Column(Modifier.padding(horizontal = ProductTokens.Settings.RowInset),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
                disabledHint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (lesson == GestureExample.WORD) {
                    TextButton(onClick = togglePractice) { Text(if (practice) "Посмотреть пример" else "Попробовать самому") }
                }
            }
        }
    }
}
