package com.govorun.lite.ui.settings

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.govorun.lite.overlay.BirdColors
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalContext
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.AppWindow
import com.adamglin.phosphoricons.regular.Check
import com.adamglin.phosphoricons.regular.HandTap
import com.adamglin.phosphoricons.regular.MagnifyingGlass
import com.adamglin.phosphoricons.regular.SquaresFour
import com.adamglin.phosphoricons.regular.Timer
import com.adamglin.phosphoricons.regular.Vibrate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.govorun.lite.model.settings.SettingsChange
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.govorun.lite.ui.design.GovorunSpacing
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.RecordingModePrefs
import com.product.ui.ProductModalSheet
import com.product.ui.SettingsSliderRow
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import kotlin.math.roundToInt

internal enum class BirdSettingsPage(val title: String) {
    APPEARANCE("Птичка"),
    CONTROLS("Управление диктовкой"),
    VISIBILITY("Где показывать птичку"),
}

@Composable
internal fun BirdSettingsDetails(
    page: BirdSettingsPage,
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onOpen: (BirdSettingsPage) -> Unit,
) {
    when (page) {
        BirdSettingsPage.APPEARANCE -> {
            FloatingBirdSettings(state, onEvent)
            SettingsSection("Управление и показ") {
                SettingsLinkRow(
                    PhosphorIcons.Regular.HandTap, "Управление диктовкой", "Завершение диктовки, удержание",
                    onClick = { onOpen(BirdSettingsPage.CONTROLS) },
                )
                SettingsDivider()
                SettingsLinkRow(
                    PhosphorIcons.Regular.AppWindow, "Где показывать", state.appFilterSummary,
                    onClick = { onOpen(BirdSettingsPage.VISIBILITY) },
                )
                if (!state.serviceEnabled) {
                    SettingsDivider()
                    SettingsLinkRow(
                        icon = PhosphorIcons.Regular.AppWindow,
                        title = "Разрешить птичку",
                        summary = "Для показа поверх приложений откройте спецвозможности Android",
                        onClick = { onEvent(SettingsEvent.OpenAccessibility) },
                    )
                }
            }
        }
        BirdSettingsPage.CONTROLS -> BirdControlSettings(state, onEvent)
        BirdSettingsPage.VISIBILITY -> BirdVisibilitySettings(state, onEvent)
    }
}

@Composable
private fun FloatingBirdSettings(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsSection("Положение") {
        BubbleSideSetting(state.bubbleSide) { onEvent(SettingsEvent.Change(SettingsChange.SetBubbleSide(it))) }
        SettingsDivider()
        SettingsSliderRow(
            title = "Отступ от края",
            valueText = if (state.edgeMarginCustomized) "${state.edgeMargin} dp" else "Стандартный",
            value = state.edgeMargin.coerceAtMost(state.edgeMarginMax).toFloat(),
            range = Prefs.BUBBLE_EDGE_MARGIN_MIN.toFloat()..state.edgeMarginMax.toFloat(),
            steps = (state.edgeMarginMax - Prefs.BUBBLE_EDGE_MARGIN_MIN) / Prefs.BUBBLE_EDGE_MARGIN_STEP - 1,
            onValueChange = { onEvent(SettingsEvent.Change(SettingsChange.SetEdgeMargin(it.roundToInt()))) },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Зафиксировать позицию",
            checked = state.positionLocked,
            onCheckedChange = { onEvent(SettingsEvent.Change(SettingsChange.SetPositionLocked(it))) },
        )
    }
    SettingsSection("Оформление") {
        SettingsSliderRow(
            title = "Размер",
            valueText = percent(state.bubbleSize),
            value = state.bubbleSize,
            range = Prefs.BUBBLE_SIZE_MIN..Prefs.BUBBLE_SIZE_MAX,
            steps = 13,
            onValueChange = { onEvent(SettingsEvent.Change(SettingsChange.SetBubbleSize(it))) },
        )
        SettingsDivider()
        SettingsSliderRow(
            title = "Прозрачность в покое",
            valueText = percent(state.bubbleAlpha),
            value = state.bubbleAlpha,
            range = Prefs.BUBBLE_ALPHA_MIN..Prefs.BUBBLE_ALPHA_MAX,
            steps = 13,
            onValueChange = { onEvent(SettingsEvent.Change(SettingsChange.SetBubbleAlpha(it))) },
        )
        SettingsDivider()
        SettingsSliderRow(
            title = "Прозрачность при записи",
            valueText = percent(state.recordingAlpha),
            value = state.recordingAlpha,
            range = Prefs.BUBBLE_ALPHA_MIN..Prefs.BUBBLE_ALPHA_MAX,
            steps = 13,
            onValueChange = { onEvent(SettingsEvent.Change(SettingsChange.SetBubbleRecordingAlpha(it))) },
        )
        SettingsDivider()
        BirdColorSetting(state.birdColor) { onEvent(SettingsEvent.Change(SettingsChange.SetBirdColor(it))) }
        SettingsDivider()
        SettingsLinkRow(
            title = "Сбросить внешний вид",
            summary = "Сторона, цвет, размер, прозрачность и отступ — как при установке",
            onClick = { onEvent(SettingsEvent.ResetAppearance) },
        )
    }
}

private fun percent(value: Float) = (value * 100).roundToInt().toString() + "%"

@Composable
private fun BirdControlSettings(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsSection("Кнопка диктовки") {
        RecordingModeSetting(state.recordingMode) {
            onEvent(SettingsEvent.Change(SettingsChange.SetRecordingMode(it)))
        }
        if (state.dictationSurface != DictationSurface.KEYBOARD) {
            SettingsDivider()
            SettingsSwitchRow(
                title = "Вибрация птички",
                summary = "Отклик при записи и двойной сигнал при ошибке",
                checked = state.haptics,
                onCheckedChange = { onEvent(SettingsEvent.Change(SettingsChange.SetHaptics(it))) },
                icon = PhosphorIcons.Regular.Vibrate,
            )
        }
    }
    SettingsSection("Дополнительно") {
        VolumeKeySetting(
            checked = state.volumeKey,
            accessibilityEnabled = state.serviceEnabled,
            unavailable = state.volumeKeyUnavailable,
            onChange = { onEvent(SettingsEvent.Change(SettingsChange.SetVolumeKey(it))) },
            onAccessibility = { onEvent(SettingsEvent.RequestVolumeKeyAccess) },
            onRecover = { onEvent(SettingsEvent.OpenAccessibility) },
        )

    }
}

@Composable
private fun BirdVisibilitySettings(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsCells(2, title = "Показ в приложениях") { row ->
        if (row == 0) {
            SettingsSwitchRow(
                title = "Скрывать в строках поиска",
                checked = state.hideInSearch,
                onCheckedChange = { onEvent(SettingsEvent.Change(SettingsChange.SetHideInSearch(it))) },
                icon = PhosphorIcons.Regular.MagnifyingGlass,
            )
        } else {
            SettingsLinkRow(
                PhosphorIcons.Regular.AppWindow, "Выбрать приложения", state.appFilterSummary,
                onClick = { onEvent(SettingsEvent.OpenAppFilter) },
            )
        }
    }
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        SettingsSection("Выделение текста") {
            SettingsSwitchRow(
                title = "Кнопка «А» при выделении",
                summary = "Кнопка появляется, когда приложение передаёт выделенный текст.",
                checked = state.birdSelectionEdit,
                onCheckedChange = { onEvent(SettingsEvent.Change(SettingsChange.SetBirdSelectionEdit(it))) },
            )
        }
    }
}

@Composable
private fun RecordingModeSetting(
    selected: String,
    onSelected: (String) -> Unit,
) {
    var sheetOpen by remember { mutableStateOf(false) }
    val options = listOf(
        RecordingModePrefs.AFTER_PAUSE to "После паузы",
        RecordingModePrefs.REPEAT_TAP to "Повторным нажатием",
    )
    val current = options.firstOrNull { it.first == selected } ?: options.first()
    SettingsLinkRow(
        icon = PhosphorIcons.Regular.Timer,
        title = "Завершение диктовки",
        summary = if (current.first == RecordingModePrefs.AFTER_PAUSE) "В этом режиме текст вставляется без улучшения" else null,
        value = current.second,
        onClick = { sheetOpen = true },
    )
    if (sheetOpen) {
        SettingsChoiceSheet(
            title = "Завершение диктовки",
            selected = current,
            options = options,
            optionLabel = Pair<String, String>::second,
            onSelected = { onSelected(it.first) },
            onDismissRequest = { sheetOpen = false },
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun BubbleSideSetting(
    selected: String,
    title: String = "Сторона экрана",
    onSelected: (String) -> Unit,
) {
    val options = listOf(
        Prefs.BUBBLE_SIDE_LEFT to "Слева",
        Prefs.BUBBLE_SIDE_RIGHT to "Справа",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = GovorunSpacing.xLarge, vertical = GovorunSpacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        SingleChoiceSegmentedButtonRow {
            options.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = value == selected,
                    onClick = { onSelected(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                ) { Text(label) }
            }
        }
    }
}

/** The strong (recording) tone of a bird colour and the colour drawn on it. */
@Composable
private fun birdAccent(id: String): Pair<Color, Color> {
    val tone = BirdColors.tone(LocalContext.current, id)
    return Color(tone.fill) to Color(tone.onFill)
}

/** A Material colour swatch: a filled circle, ringed and ticked when selected. */
@Composable
private fun BirdSwatch(id: String, selected: Boolean, size: Dp) {
    val (accent, onAccent) = birdAccent(id)
    Box(
        modifier = Modifier
            .size(size)
            .then(
                if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape).padding(4.dp)
                else Modifier,
            )
            .clip(CircleShape)
            .background(accent),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                PhosphorIcons.Regular.Check,
                contentDescription = null,
                tint = onAccent,
                modifier = Modifier.size(size * 0.4f),
            )
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun BirdColorSetting(
    selected: String,
    onSelected: (String) -> Unit,
) {
    var sheetOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { sheetOpen = true }
            .padding(horizontal = GovorunSpacing.xLarge, vertical = GovorunSpacing.large),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Цвет птички", style = MaterialTheme.typography.bodyMedium)
            Text(
                BirdColors.label(selected),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BirdSwatch(selected, selected = false, size = 28.dp)
    }
    if (sheetOpen) {
        ProductModalSheet(onDismissRequest = { sheetOpen = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = ProductTokens.Spacing.Section).padding(bottom = ProductTokens.Spacing.Screen)) {
                Text("Цвет птички", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(GovorunSpacing.large))
                Column(Modifier.selectableGroup()) {
                    BirdColors.ids.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth()) {
                            row.forEach { id ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(MaterialTheme.shapes.medium)
                                        .selectable(
                                            selected = id == selected,
                                            role = Role.RadioButton,
                                            onClick = {
                                                onSelected(id)
                                                sheetOpen = false
                                            },
                                        )
                                        .padding(vertical = GovorunSpacing.medium),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    BirdSwatch(id, selected = id == selected, size = 48.dp)
                                    Text(
                                        BirdColors.label(id),
                                        style = MaterialTheme.typography.labelLarge,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = GovorunSpacing.small),
                                    )
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}
