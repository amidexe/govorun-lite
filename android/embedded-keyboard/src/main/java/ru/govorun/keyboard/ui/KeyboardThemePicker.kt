// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.product.ui.ProductModalSheet
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.SettingsSliderRow
import com.product.ui.SettingsSwitchRow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R

private const val SYSTEM_COLOR = "dynamic"
private val themeModes = listOf("system" to "Как в системе", "light" to "Светлая", "dark" to "Тёмная")
private val solidThemes = listOf(
    KeyboardStarterTheme.GRAPHITE, KeyboardStarterTheme.MINT, KeyboardStarterTheme.AZURE,
    KeyboardStarterTheme.PEONY, KeyboardStarterTheme.CASHMERE,
).map { it.id }
private val gradientThemes = listOf(
    KeyboardStarterTheme.IRIS, KeyboardStarterTheme.LAGOON, KeyboardStarterTheme.OPAL,
    KeyboardStarterTheme.MALACHITE, KeyboardStarterTheme.GARNET,
).map { it.id }
private val contrastThemes = listOf(
    KeyboardStarterTheme.CONTRAST, KeyboardStarterTheme.CONTRAST_BLUE, KeyboardStarterTheme.CONTRAST_BURGUNDY,
).map { it.id }
private val starterThemes = solidThemes + gradientThemes + contrastThemes
internal val otherThemes = mapOf("porcelain" to "Фарфор", "rose" to "Розовый", "green" to "Зелёный",
    "blue" to "Синий", "plum" to "Сливовый")

internal fun keyboardThemeName(id: String): String =
    KeyboardStarterTheme.find(id)?.displayName ?: otherThemes[id] ?: "Динамический цвет"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeyboardThemePicker(
    mode: String,
    currentTheme: String,
    contours: Boolean,
    keyDepth: Boolean,
    haze: RecordingHaze,
    birdOnLeft: Boolean,
    save: (SharedPreferences.Editor.() -> Unit) -> Unit,
) {
    var previewTheme by rememberSaveable { mutableStateOf<String?>(null) }
    var previewContours by rememberSaveable { mutableStateOf(contours) }
    var previewKeyDepth by rememberSaveable { mutableStateOf(keyDepth) }
    var previewHaze by rememberSaveable { mutableStateOf(haze) }
    var showOtherColors by rememberSaveable { mutableStateOf(false) }
    val selectedTheme = currentTheme.takeIf { it in starterThemes || it in otherThemes }
        ?: SYSTEM_COLOR
    val open: (String) -> Unit = {
        previewContours = contours
        previewKeyDepth = keyDepth
        previewHaze = haze
        previewTheme = it
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        themeModes.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = mode == value || value == "system" && mode !in listOf("light", "dark"),
                onClick = { save { putString("mode", value) } },
                shape = SegmentedButtonDefaults.itemShape(index, themeModes.size),
                icon = {},
            ) { Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        ThemeHeading("Система")
        ThemeTile(SYSTEM_COLOR, mode, selectedTheme, Modifier.fillMaxWidth(), wide = true, open = open)
    }
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        ThemeHeading("Цвета")
        val visibleOthers = if (showOtherColors) otherThemes.keys.toList()
            else listOf(selectedTheme).filter { it in otherThemes }
        ThemeTiles(solidThemes + visibleOthers, mode, selectedTheme, open)
        TextButton(onClick = { showOtherColors = !showOtherColors }) {
            Text(if (showOtherColors) "Основные цвета" else "Ещё цвета")
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        ThemeHeading("Градиенты")
        ThemeTiles(gradientThemes, mode, selectedTheme, open)
    }
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        ThemeHeading("Контрастные")
        ThemeTiles(contrastThemes, mode, selectedTheme, open)
    }
    previewTheme?.let { theme ->
        ProductModalSheet(onDismissRequest = { previewTheme = null }) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = ProductTokens.Spacing.Section, end = ProductTokens.Spacing.Section,
                        bottom = ProductTokens.Spacing.Screen),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg),
            ) {
                KeyboardThemePreview(theme, mode, previewContours, previewKeyDepth, birdOnLeft, previewHaze)
                SettingsCells(3) { row ->
                    when (row) {
                        0 -> SettingsSwitchRow("Контуры клавиш", checked = previewContours,
                            onCheckedChange = { previewContours = it })
                        1 -> SettingsSwitchRow(
                            title = "Объёмные клавиши",
                            summary = if (previewContours) "Лёгкая тень под клавишами." else "Доступно с контурами клавиш.",
                            checked = previewContours && previewKeyDepth,
                            enabled = previewContours,
                            onCheckedChange = { previewKeyDepth = it },
                        )
                        else -> SettingsSliderRow(
                            title = "Дымка при записи",
                            valueText = previewHaze.label,
                            value = previewHaze.ordinal.toFloat(),
                            range = 0f..RecordingHaze.entries.lastIndex.toFloat(),
                            steps = RecordingHaze.entries.size - 2,
                            onValueChange = { previewHaze = RecordingHaze.entries[it.roundToInt()] },
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    OutlinedButton(onClick = { previewTheme = null },
                        modifier = Modifier.heightIn(min = ProductTokens.Settings.Action)) { Text("Отмена") }
                    Button(
                        onClick = {
                            save {
                                putString("color", theme)
                                putBoolean("borders", previewContours)
                                putBoolean(KeyboardPreferences.KEY_DEPTH, previewKeyDepth)
                                setRecordingHaze(previewHaze)
                            }
                            previewTheme = null
                        },
                        modifier = Modifier.heightIn(min = ProductTokens.Settings.Action),
                    ) { Text("Применить") }
                }
            }
        }
    }
}

@Composable
private fun ThemeHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun ThemeTiles(themes: List<String>, mode: String, selectedTheme: String, open: (String) -> Unit) {
    themes.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row.forEach { id -> ThemeTile(id, mode, selectedTheme, Modifier.weight(1f), wide = false, open = open) }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun ThemeTile(id: String, mode: String, selectedTheme: String, modifier: Modifier, wide: Boolean, open: (String) -> Unit) {
    val palette = Appearance.palette(LocalContext.current, mode, id)
    val active = selectedTheme == id
    val shape = if (wide) MaterialTheme.shapes.large else MaterialTheme.shapes.medium
    val tappable = modifier.clip(shape).semantics { selected = active }.clickable(role = Role.Button) { open(id) }
    val name = keyboardThemeName(id)
    if (wide) {
        Row(tappable.background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemeSwatch(id, palette, active, Modifier.width(66.dp).aspectRatio(1.5f))
            Text(name, style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        Column(tappable) {
            ThemeSwatch(id, palette, active, Modifier.fillMaxWidth().aspectRatio(1.5f))
            Text(name, Modifier.padding(start = 2.dp, top = 5.dp, bottom = 3.dp),
                style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ThemeSwatch(id: String, palette: Palette, active: Boolean, modifier: Modifier) {
    val shape = MaterialTheme.shapes.medium
    val colors = MaterialTheme.colorScheme
    Box(modifier.background(themeBrush(id, palette), shape)
        .border(if (active) 2.dp else 1.dp, if (active) colors.primary else colors.outlineVariant, shape)) {
        Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(4) {
                    Box(Modifier.weight(1f).height(5.dp).background(Color(palette.key), CircleShape))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(Modifier.weight(3f).height(6.dp).background(Color(palette.special), CircleShape))
                val enter = if (palette.accentEnter) palette.accent else palette.special
                Box(Modifier.weight(1f).height(6.dp).background(Color(enter), CircleShape))
            }
        }
        if (active) {
            Surface(Modifier.align(Alignment.TopEnd).padding(4.dp).size(17.dp), shape = CircleShape,
                color = colors.primary, contentColor = colors.onPrimary) {
                Icon(painterResource(R.drawable.ic_done), null, Modifier.padding(3.dp))
            }
        }
    }
}

internal fun themeBrush(id: String, palette: Palette): Brush {
    val start = Color(palette.background)
    val end = KeyboardStarterTheme.find(id)?.gradientEnd(palette.background)
    return if (end == null) androidx.compose.ui.graphics.SolidColor(start)
    else Brush.linearGradient(listOf(start, Color(end)))
}

@Composable
private fun KeyboardThemePreview(
    id: String, mode: String, contours: Boolean, keyDepth: Boolean, birdOnLeft: Boolean, haze: RecordingHaze,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val dark = mode == "dark" || mode != "light" && systemDark
    val alternateMode = if (dark) "light" else "dark"
    var comparing by remember(id, mode, dark) { mutableStateOf(false) }
    val shownDark = dark != comparing
    val palette = Appearance.palette(context, if (comparing) alternateMode else mode, id)
    val previewLayout = Appearance.prefs(context).savedKeyboardLayout()
    val description = if (previewLayout.russian) "Предпросмотр русской раскладки" else "Предпросмотр английской раскладки"
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm),
        verticalAlignment = Alignment.CenterVertically) {
        Text(keyboardThemeName(id), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton(
            onClick = { comparing = !comparing },
            modifier = Modifier.semantics {
                stateDescription = if (shownDark) "Ночной предпросмотр" else "Дневной предпросмотр"
            },
        ) {
            Text(if (shownDark) "Показать день" else "Показать ночь")
        }
    }
    Column(Modifier.fillMaxWidth().clip(shape).background(themeBrush(id, palette), shape)
        .semantics { contentDescription = description }) {
        ThemeRecordingPreview(id, palette, contours, birdOnLeft, haze)
        AndroidView(
            factory = {
                KeyboardSurface(it, action = {}, swipe = {}, cursor = {}, startDeleteRepeat = { null }).apply {
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    keyboardLayout = previewLayout
                }
            },
            modifier = Modifier.fillMaxWidth(),
            update = { it.setThemePreview(palette, contours, keyDepth) },
        )
    }
}

@Composable
private fun ThemeRecordingPreview(id: String, palette: Palette, contours: Boolean, birdOnLeft: Boolean, haze: RecordingHaze) {
    val context = LocalContext.current
    val bird = remember(context) { (context.applicationContext as EmbeddedVoiceProvider).createBird(context) }
    val tint = keyboardToolbarTint(palette, contours)
    val surface = keyboardRecordingSurface(palette.background,
        KeyboardStarterTheme.find(id)?.gradientEnd(palette.background), palette.text, tint)
    var replay by remember(id) { mutableIntStateOf(0) }
    val lightAlpha = remember(id, contours) { Animatable(1f) }
    var sampleSpeech by remember(id, contours) { mutableStateOf(false) }
    LaunchedEffect(lightAlpha, haze, replay) {
        lightAlpha.snapTo(1f)
        sampleSpeech = false
        delay(750)
        sampleSpeech = true
        delay(1_350)
        sampleSpeech = false
        delay(2_400)
        lightAlpha.animateTo(0f, tween(200))
    }
    // The hit target and the glow both use the center of the same 48 dp slot.
    val inset by rememberUpdatedState(with(LocalDensity.current) { 28.dp.toPx() })
    val onLeft by rememberUpdatedState(birdOnLeft)
    val place = { bar: KeyboardRecordingBar ->
        val center = if (onLeft) inset else bar.width - inset
        bar.setOrigin(center, center)
        bar.setLightBounds(0, bar.height, 0f)
    }
    Box(Modifier.fillMaxWidth().height(48.dp).background(Color(tint))) {
        AndroidView(
            factory = {
                KeyboardRecordingBar(it).apply {
                    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(this) }
                }
            },
            modifier = Modifier.matchParentSize().graphicsLayer { alpha = lightAlpha.value },
            update = { bar ->
                place(bar)
                val visible = lightAlpha.value > 0f
                val phase = if (visible) VoicePhase.LISTENING else VoicePhase.READY
                bar.setLight(visible && haze != RecordingHaze.OFF,
                    KeyboardRecordingLight.Style(palette, surface, palette.text, palette.muted, haze))
                bar.setSpeechActive(sampleSpeech)
                bar.setIndicator(phase.takeIf { visible })
                bar.setIndicatorInk(palette.muted)
                bar.setSpeechLevel(if (sampleSpeech) .65f else 0f)
                bar.render(phase)
                bird.render(phase, palette.muted)
            },
        )
        Icon(painterResource(if (lightAlpha.value > 0f) R.drawable.ic_dictation_cancel else R.drawable.ic_keyboard_commands), null,
            Modifier.align(if (birdOnLeft) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 16.dp).size(20.dp),
            tint = Color(palette.muted))
        IconButton(
            onClick = { replay++ },
            modifier = Modifier.align(if (birdOnLeft) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 4.dp).size(48.dp).semantics {
                    contentDescription = "Показать индикацию записи"
                },
        ) {
            AndroidView(factory = { bird.view }, modifier = Modifier.size(38.dp))
        }
    }
}
