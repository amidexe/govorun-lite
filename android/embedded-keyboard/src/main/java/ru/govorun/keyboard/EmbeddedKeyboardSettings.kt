// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.BookOpenText
import com.adamglin.phosphoricons.regular.Clipboard
import com.adamglin.phosphoricons.regular.HandSwipeLeft
import com.adamglin.phosphoricons.regular.Keyboard
import com.adamglin.phosphoricons.regular.Palette
import com.adamglin.phosphoricons.regular.SpeakerHigh
import com.adamglin.phosphoricons.regular.SquaresFour
import com.adamglin.phosphoricons.regular.TextAa
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsDestination
import com.product.ui.SettingsDestinationList
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSliderRow
import com.product.ui.SettingsSwitchRow
import com.product.ui.productSettingsPadding
import kotlin.math.roundToInt
import ru.govorun.keyboard.suggestions.KEY_AUTO_CORRECT
import ru.govorun.keyboard.suggestions.KEY_SPACE_COMPLETION
import ru.govorun.keyboard.ui.*

class SetupActivity : ComponentActivity() {
    private enum class Section(val title: String, val icon: ImageVector, val summary: String? = null) {
        APPEARANCE("Внешний вид", PhosphorIcons.Regular.Palette, "Тема, высота и шрифт"),
        THEME("Тема", PhosphorIcons.Regular.Palette),
        SOUND("Звук и вибрация", PhosphorIcons.Regular.SpeakerHigh),
        KEYS("Клавиши и эмодзи", PhosphorIcons.Regular.Keyboard),
        INPUT("Набор текста", PhosphorIcons.Regular.TextAa, "Автоисправление, подсказки и улучшение текста"),
        GESTURES("Жесты", PhosphorIcons.Regular.HandSwipeLeft, "Набор свайпом, курсор и смена языка"),
        TOOLBAR("Панель клавиатуры", PhosphorIcons.Regular.SquaresFour, "Кнопки и разделение клавиатуры"),
        CLIPBOARD("Буфер обмена", PhosphorIcons.Regular.Clipboard),
        PERSONAL("Персонализация", PhosphorIcons.Regular.BookOpenText, "Личные подсказки и словарь Android"),
        BLOCKED_WORDS("Скрытые подсказки", PhosphorIcons.Regular.BookOpenText),
    }

    private data class Options(val mode: String, val color: String, val extraRow: ExtraRow, val landscapeDigits: Boolean, val borders: Boolean,
        val keyDepth: Boolean,
        val vibration: Boolean, val dictationVibration: Boolean, val vibrationBlock: KeyboardVibrationBlock?,
        val learning: Boolean, val wordSwipe: Boolean, val trail: Boolean,
        val portraitHeight: Int, val landscapeHeight: Int, val automaticBottom: Boolean, val manualBottom: Int, val font: Int, val weight: Int,
        val spaceGestures: KeyboardSpaceGestureOptions, val gestureDelete: Boolean, val autoCaps: Boolean,
        val doubleSpacePeriod: Boolean, val punctuationSpaces: Boolean, val longPressDigits: Boolean, val symbolHints: Boolean,
        val keyPressPreview: Boolean, val sound: Boolean,
        val wordSuggestions: WordSuggestionMode, val dynamicSuggestions: Boolean,
        val suggestImprovements: Boolean, val autoCorrect: Boolean,
        val spaceCompletion: Boolean, val profanity: Boolean, val haze: RecordingHaze,
        val panelGestures: Boolean, val floatingLandscape: Boolean, val utilityKey: KeyboardUtilityKey,
        val swapCommaAndUtility: Boolean,
        val hardwareKeyboardMode: HardwareKeyboardMode, val compactInLandscape: Boolean,
        val split: SplitOptions, val deleteAcceleration: Boolean,
        val clipboard: KeyboardClipboardPreferences.Values, val autoCollapseFloating: Boolean, val symbolHoldMs: Int,
        val systemUserDictionary: Boolean, val saveNewWordsToAndroid: Boolean, val autoCommands: Boolean,
        val landscapeSymbols: Boolean, val symbols: RowConfig)

    private lateinit var options: MutableState<Options>
    private val provider get() = applicationContext as EmbeddedVoiceProvider
    private val prefs get() = Appearance.prefs(this)
    private var initialSection by mutableStateOf<Section?>(null)
    private var navigationRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (openGeneralSettings(intent)) return
        enableEdgeToEdge()
        initialSection = requestedSection(intent)
        options = mutableStateOf(readOptions())
        setContent {
            provider.KeyboardSettingsTheme {
                settings(options.value)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (openGeneralSettings(intent)) return
        navigationRequest++
        initialSection = requestedSection(intent)
        options.value = readOptions()
    }

    override fun onResume() {
        super.onResume()
        if (::options.isInitialized) options.value = readOptions()
    }

    private fun openGeneralSettings(intent: Intent): Boolean {
        if (intent.action != OPEN_SETTINGS || requestedSection(intent) != null) return false
        provider.openGovorun(this)
        finish()
        return true
    }

    private fun requestedSection(intent: Intent): Section? = when {
        intent.getBooleanExtra(EXTRA_TOOLBAR, false) -> Section.TOOLBAR
        intent.getBooleanExtra(EXTRA_PROOFREADING, false) -> Section.INPUT
        else -> null
    }

    private fun readOptions() = Options(prefs.getString("mode", "system").orEmpty(), prefs.getString("color", "dynamic").orEmpty(),
        prefs.extraRow(), prefs.getBoolean(KeyboardPreferences.LANDSCAPE_DIGITS, true), prefs.getBoolean("borders", true),
        prefs.getBoolean(KeyboardPreferences.KEY_DEPTH, false), prefs.keyboardVibrationEnabled(),
        prefs.keyboardDictationVibrationEnabled(), keyboardVibrationBlock(),
        prefs.getBoolean("learn_words", true),
        prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true),
        SwipeTrailSetting.enabled(prefs.getString(SwipeTrailSetting.PREF, null)),
        KeyboardPreferences.height(prefs, landscape = false), KeyboardPreferences.height(prefs, landscape = true),
        KeyboardPreferences.automaticBottom(prefs), KeyboardPreferences.manualBottom(prefs), prefs.getInt(KeyboardPreferences.FONT, 0),
        KeyboardTypography.weight(this),
        KeyboardSpaceGestureOptions.read(prefs),
        prefs.getBoolean(KeyboardPreferences.GESTURE_DELETE, true), prefs.getBoolean(KeyboardPreferences.CAPITALS, true),
        KeyboardPreferences.doubleSpacePeriod(prefs), KeyboardPreferences.punctuationSpaces(prefs),
        prefs.getBoolean(KeyboardPreferences.LONG_PRESS_DIGITS, true),
        KeyboardPreferences.symbolHints(prefs), KeyboardPreferences.keyPressPreviewEnabled(prefs),
        prefs.getBoolean(KeyboardPreferences.SOUND, false),
        WordSuggestionMode.read(prefs), KeyboardPreferences.dynamicSuggestions(prefs),
        KeyboardPreferences.suggestImprovements(prefs),
        prefs.getBoolean(KEY_AUTO_CORRECT, true), prefs.getBoolean(KEY_SPACE_COMPLETION, false),
        prefs.getBoolean(KeyboardPreferences.PROFANITY, true),
        prefs.recordingHaze(),
        prefs.keyboardPanelGesturesEnabled(),
        prefs.landscapeDockMovable(),
        KeyboardUtilityKey.read(prefs),
        prefs.getBoolean(KeyboardPreferences.SWAP_COMMA_AND_UTILITY, false),
        HardwareKeyboardMode.read(prefs), KeyboardPreferences.compactInLandscape(prefs),
        SplitOptions.read(prefs),
        prefs.backspaceAccelerationEnabled(), KeyboardClipboardPreferences.read(prefs),
        prefs.getBoolean(FLOATING_AUTO_COLLAPSE, true), KeyboardPreferences.symbolHoldMs(prefs),
        KeyboardPreferences.systemUserDictionaryEnabled(prefs), KeyboardPreferences.saveNewWordsToAndroid(prefs),
        prefs.getBoolean(KeyboardPreferences.AUTO_COMMANDS, false),
        prefs.getBoolean(LANDSCAPE_SYMBOLS, true), prefs.symbolConfig())
    private fun save(change: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(change).apply()
        options.value = readOptions()
    }
    @Composable
    private fun settings(values: Options) {
        var route by rememberSaveable(navigationRequest) { mutableStateOf(initialSection?.name) }
        val section = route?.let { name -> Section.entries.firstOrNull { it.name == name } }
        val goBack = {
            if (section == null || initialSection == section) finish()
            else route = when (section) {
                Section.PERSONAL -> Section.INPUT.name
                Section.THEME -> Section.APPEARANCE.name
                Section.BLOCKED_WORDS -> Section.PERSONAL.name
                else -> null
            }
        }
        var editedShortcut by remember { mutableStateOf<KeyboardStyleShortcut?>(null) }
        val sectionState = rememberSaveableStateHolder()
        var showingGestures by rememberSaveable(navigationRequest, route) { mutableStateOf(false) }
        var editingSymbols by rememberSaveable(navigationRequest, route) { mutableStateOf(false) }
        if (editingSymbols) {
            SymbolRowEditor(values.symbols, values.landscapeSymbols, values.symbolHoldMs > 0,
                onBack = { editingSymbols = false }) { symbols, landscape, updatedSets ->
                save {
                    if (updatedSets != null) putStringSet(SAVED_SYMBOL_ROWS, updatedSets.encodeSets())
                    if (symbols == RowConfig()) remove(CUSTOM_SYMBOLS) else putString(CUSTOM_SYMBOLS, symbols.encode())
                    putBoolean(LANDSCAPE_SYMBOLS, landscape)
                }
                editingSymbols = false
            }
            return
        }
        if (showingGestures) {
            val close = { showingGestures = false }
            BackHandler(onBack = close)
            KeyboardGestureExamples(onBack = close)
            return
        }
        editedShortcut?.let { shortcut ->
            KeyboardShortcutEditorScreen(shortcut, Appearance.palette(this), onBack = { editedShortcut = null }) { next ->
                save { KeyboardEditingStyles.saveShortcut(this, next) }
                editedShortcut = null
            }
            return
        }
        sectionState.SaveableStateProvider("keyboard-settings") {
            BackHandler(onBack = goBack)
            val title = when (section) {
                Section.BLOCKED_WORDS -> stringResource(R.string.keyboard_hidden_words)
                Section.CLIPBOARD -> stringResource(R.string.keyboard_clipboard)
                else -> section?.title ?: "Настройки клавиатуры"
            }
            ProductSettingsScaffold(title = title, onBack = goBack) { insets ->
                val content = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()
                Column(content) {
                    key(section) {
                        val area = Modifier.weight(1f).fillMaxWidth()
                        if (section == Section.BLOCKED_WORDS) KeyboardBlockedWordsSettings(area)
                        else Column(area.verticalScroll(rememberScrollState()).padding(productSettingsPadding()),
                            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap)) {
                            when (section) {
                                null -> settingsHome { route = it.name }
                                Section.SOUND -> KeyboardSoundSettings(values.sound, values.vibration,
                                    values.dictationVibration, values.vibrationBlock, ::save)
                                Section.TOOLBAR -> toolbar(values) { editedShortcut = it }
                                Section.CLIPBOARD -> KeyboardClipboardSettings(this@SetupActivity, values.clipboard, provider, ::save)
                                Section.THEME -> KeyboardThemePicker(values.mode, values.color, values.borders,
                                    values.keyDepth, values.haze, provider.keyboardControlsOnLeft, ::save)
                                else -> input(values, section, { showingGestures = true }, { editingSymbols = true }) { route = it.name }
                            }
                        }
                    }
                    KeyboardTestButton { provider.openKeyboardSetupIfNeeded(this@SetupActivity) }
                }
            }
        }
    }

    @Composable
    private fun settingsHome(open: (Section) -> Unit) {
        val sections = listOf(
            Section.APPEARANCE, Section.KEYS, Section.INPUT, Section.GESTURES, Section.TOOLBAR, Section.CLIPBOARD, Section.SOUND,
        )
        val backup = provider.keyboardBackupDestination(this) { options.value = readOptions() }
        SettingsDestinationList(sections.map { section ->
            val clipboard = section == Section.CLIPBOARD
            SettingsDestination(
                if (clipboard) stringResource(R.string.keyboard_clipboard) else section.title,
                section.icon,
                if (clipboard) stringResource(R.string.keyboard_clipboard_settings_summary) else section.summary,
            ) { open(section) }
        } + backup)
    }

    @Composable
    private fun sectionRow(section: Section, open: (Section) -> Unit) {
        SettingsLinkRow(section.icon, section.title, summary = section.summary, onClick = { open(section) })
    }

    @Composable
    private fun toolbar(values: Options, onEditShortcut: (KeyboardStyleShortcut) -> Unit) {
        KeyboardToolbarSettings(
            prefs, provider, onEditShortcut, values.autoCommands,
            values.dynamicSuggestions.takeIf { values.wordSuggestions.show },
            onPosition = { save { putBoolean(KeyboardPreferences.DYNAMIC_SUGGESTIONS, it) } },
            onAutoCommands = { enabled -> save { putBoolean(KeyboardPreferences.AUTO_COMMANDS, enabled) } },
        ) {
            WideKeyboardSettings(
                landscapePanelMode(values.compactInLandscape, values.floatingLandscape),
                values.split, values.autoCollapseFloating, ::save,
            )
        }
    }

    @Composable
    private fun emojiSettings() {
        row("Эмодзи", "Закреплённые, недавние и свои наборы") {
            startActivity(Intent(this@SetupActivity, KeyboardEmojiSettingsActivity::class.java))
        }
    }

    @Composable
    private fun input(values: Options, section: Section, openGestures: () -> Unit, openSymbols: () -> Unit, open: (Section) -> Unit) {
        var choosingWordDestination by remember { mutableStateOf(false) }
        var choosingWeight by remember { mutableStateOf(false) }
        var choosingHardwareKeyboard by remember { mutableStateOf(false) }
        var clearing by remember { mutableStateOf(false) }
        if (section == Section.APPEARANCE) {
            group("Оформление") {
                row("Тема", keyboardThemeName(values.color)) { open(Section.THEME) }
            }
            group("Размеры и шрифт") {
                var heightExpanded by rememberSaveable { mutableStateOf(false) }
                val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val currentHeight = if (landscape) values.landscapeHeight else values.portraitHeight
                FeedSectionHeader(
                    title = stringResource(R.string.keyboard_height_title),
                    trailingText = if (heightExpanded) null else "${currentHeight}%",
                    expanded = heightExpanded,
                    onToggle = { heightExpanded = !heightExpanded },
                )
                if (heightExpanded) {
                    KeyboardHeightSlider(landscape = false, percent = values.portraitHeight) {
                        save { putInt(KeyboardPreferences.heightKey(false), it) }
                    }
                    KeyboardHeightSlider(landscape = true, percent = values.landscapeHeight) {
                        save { putInt(KeyboardPreferences.heightKey(true), it) }
                    }
                }
                divider()
                val fonts = KeyboardPreferences.fontChoices
                val manualFont = values.font.takeIf { it > 0 }?.coerceIn(KeyboardPreferences.fontPercentages)
                val systemPercent = (LocalConfiguration.current.fontScale * 100f).roundToInt()
                toggle("Системный размер шрифта", manualFont == null) { automatic ->
                    save {
                        if (automatic) {
                            putInt(KeyboardPreferences.LAST_MANUAL_FONT, values.font)
                            remove(KeyboardPreferences.FONT)
                        } else {
                            val last = prefs.getInt(KeyboardPreferences.LAST_MANUAL_FONT, systemPercent)
                            putInt(KeyboardPreferences.FONT, last.coerceIn(KeyboardPreferences.fontPercentages))
                        }
                    }
                }
                if (manualFont != null) {
                    divider()
                    SettingsSliderRow("Размер шрифта клавиш", "$manualFont%",
                        fonts.indices.minBy { kotlin.math.abs(fonts[it] - manualFont) }.toFloat(),
                        0f..fonts.lastIndex.toFloat(), fonts.size - 2,
                    ) { index -> save { putInt(KeyboardPreferences.FONT, fonts[index.roundToInt()]) } }
                }
                divider()
                row("Толщина шрифта", KeyboardTypography.weightLabel(values.weight)) { choosingWeight = true }
            }
            group("Положение клавиатуры") {
                toggle("Системные отступы", values.automaticBottom) { save { putBoolean(KeyboardPreferences.AUTO_BOTTOM, it) } }
                if (!values.automaticBottom) {
                    divider()
                    val steps = KeyboardPreferences.manualBottomSteps
                    SettingsSliderRow("Отступ снизу", "${values.manualBottom} dp", steps.indexOf(values.manualBottom).toFloat(),
                        0f..steps.lastIndex.toFloat(), steps.size - 2,
                    ) { index -> save { putInt(KeyboardPreferences.MANUAL_BOTTOM, steps[index.roundToInt()]) } }
                }
            }
            KeyboardAppearanceReset { save { KeyboardPreferences.resetAppearance(this) } }
        }
        if (section == Section.KEYS) {
            group("Раскладка") {
                emojiSettings()
                divider()
                KeyboardUtilityKeySettings(values.utilityKey, values.swapCommaAndUtility, ::save)
                divider()
                ExtraRowSettings(values.extraRow, values.landscapeDigits, values.longPressDigits,
                    values.symbols, values.landscapeSymbols, openSymbols, ::save)
                divider()
                toggle("Подсказки спецсимволов", values.symbolHints,
                    summary = "Подписи на буквенной клавиатуре и обеих страницах цифр и знаков") {
                    save { putBoolean(KeyboardPreferences.SYMBOL_HINTS, it) }
                }
            }
            group("Поведение клавиш") {
                toggle("Буква над клавишей при нажатии", values.keyPressPreview) {
                    save { putBoolean(KeyboardPreferences.KEY_PRESS_PREVIEW, it) }
                }
                divider()
                KeyboardHoldSetting(values.symbolHoldMs) { value ->
                    save {
                        // Preserve the effective preview setting when changing a legacy hold duration.
                        putBoolean(KeyboardPreferences.KEY_PRESS_PREVIEW, values.keyPressPreview)
                        putInt(KeyboardPreferences.SYMBOL_HOLD_MS, value)
                    }
                }
                divider()
                row(stringResource(R.string.hardware_keyboard_setting), stringResource(values.hardwareKeyboardMode.label)) {
                    choosingHardwareKeyboard = true
                }
            }
        }
        if (section == Section.GESTURES) {
            group("Набор слов") {
                SettingsSwitchRow(title = "Набор свайпом",
                    summary = "Ведите по буквам слова, не отрывая палец.",
                    checked = values.wordSwipe, onCheckedChange = { save { putBoolean(KeyboardPreferences.WORD_SWIPE, it) } })
                divider()
                SettingsSwitchRow(title = "След свайпа", checked = values.trail,
                    onCheckedChange = { save { putString(SwipeTrailSetting.PREF, SwipeTrailSetting.stored(it)) } })
            }
            group("Пробел") { KeyboardSpaceGestureSettings(values.spaceGestures, ::save) }
            group("Редактирование") {
                toggle("Удаление слов жестом влево", values.gestureDelete, "Проведите влево от клавиши удаления.") {
                    save { putBoolean(KeyboardPreferences.GESTURE_DELETE, it) }
                }
                divider()
                SettingsSwitchRow(title = stringResource(R.string.keyboard_delete_acceleration),
                    summary = stringResource(R.string.keyboard_delete_acceleration_summary),
                    checked = values.deleteAcceleration, onCheckedChange = { save { putBoolean(DELETE_ACCELERATION, it) } })
            }
            group("Голосовая панель") {
                toggle("Жесты панели", values.panelGestures,
                    "Потяните птичку вниз длинным движением, чтобы свернуть клавиатуру. Чтобы убрать последнюю вставку, проведите от птички к центру.") { enabled ->
                    save { putBoolean(KEYBOARD_PANEL_SWIPE, enabled).putBoolean(DELETE_DICTATION_GESTURE, enabled) }
                    KeyboardService.instance?.refreshKeyboardSettings()
                }
            }
            group("Обучение") {
                GestureLearningRows(openGestures)
            }
        }
        if (section == Section.INPUT) {
            group("При наборе") {
                toggle("Исправлять опечатки", values.autoCorrect) { save { putBoolean(KEY_AUTO_CORRECT, it) } }
                divider()
                toggle("Начинать с заглавной буквы", values.autoCaps) { save { putBoolean(KeyboardPreferences.CAPITALS, it) } }
                divider()
                toggle("Пробелы у знаков препинания", values.punctuationSpaces) {
                    save { putBoolean(KeyboardPreferences.PUNCTUATION_SPACES, it) }
                }
                divider()
                toggle("Точка по двойному пробелу", values.doubleSpacePeriod) { save { putBoolean(KeyboardPreferences.PERIOD, it) } }
            }
            group("Над клавишами") {
                KeyboardSuggestionSettings(values.wordSuggestions, values.spaceCompletion, ::save)
                divider()
                sectionRow(Section.PERSONAL, open)
                divider()
                toggle("Предлагать улучшить текст", values.suggestImprovements,
                    summary = "После диктовки или паузы в конце абзаца") {
                    save { putBoolean(KeyboardPreferences.SUGGEST_IMPROVEMENTS, it) }
                }
            }
        }
        if (section == Section.PERSONAL) {
            val wordDestinations = listOf("Словарь Говоруна", "Словарь Android")
            val wordDestination = if (values.saveNewWordsToAndroid) 1 else 0
            group("Личный словарь Android") {
                toggle("Использовать в клавиатуре", values.systemUserDictionary,
                    summary = "Слова и сокращения из словаря Android при наборе и свайпе") {
                    save { putBoolean(KeyboardPreferences.SYSTEM_USER_DICTIONARY, it) }
                }
                if (values.systemUserDictionary && values.learning) {
                    divider()
                    row("Куда сохранять новые слова", wordDestinations[wordDestination]) { choosingWordDestination = true }
                }
                divider()
                row("Открыть личный словарь Android") {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_USER_DICTIONARY_SETTINGS))
                    } catch (_: android.content.ActivityNotFoundException) {
                        Toast.makeText(this, "Личный словарь недоступен на этом устройстве", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (choosingWordDestination) choices("Куда сохранять новые слова", wordDestinations, wordDestination,
                onDismiss = { choosingWordDestination = false },
            ) { selected -> save { putBoolean(KeyboardPreferences.SAVE_NEW_WORDS_TO_ANDROID, selected == 1) } }
            group("Личные подсказки клавиатуры") {
                toggle("Фильтр нецензурных слов", values.profanity) { save { putBoolean(KeyboardPreferences.PROFANITY, it) } }
                divider()
                SettingsSwitchRow(
                    title = "Запоминать исправления и продолжения",
                    summary = "Выученные слова и продолжения зашифрованы и хранятся только на этом телефоне. Серверы Говоруна их не получают.",
                    checked = values.learning,
                    onCheckedChange = { save { putBoolean("learn_words", it) } },
                )
                divider()
                row("Очистить личные подсказки") { clearing = true }
                divider()
                row(stringResource(R.string.keyboard_hidden_words)) { open(Section.BLOCKED_WORDS) }
            }
        }
        if (choosingHardwareKeyboard) choices(
            stringResource(R.string.hardware_keyboard_setting),
            HardwareKeyboardMode.entries.map { stringResource(it.label) },
            values.hardwareKeyboardMode.ordinal,
            onDismiss = { choosingHardwareKeyboard = false },
        ) { save { putString(HardwareKeyboardMode.PREF, HardwareKeyboardMode.entries[it].name) } }
        if (choosingWeight) choices("Толщина шрифта", KeyboardTypography.weights.map(KeyboardTypography::weightLabel),
            KeyboardTypography.weights.indexOf(values.weight), onDismiss = { choosingWeight = false }) {
            save { putInt(KeyboardTypography.WEIGHT, KeyboardTypography.weights[it]) }
        }
        if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text("Очистить личные подсказки?") },
            text = { Text("Клавиатура забудет запомненные слова и продолжения.") },
            confirmButton = { TextButton(onClick = {
                clearing = false
                PersonalDictionary.clear(this) { success ->
                    Toast.makeText(this, if (success) "Личные подсказки очищены" else "Не удалось очистить личные подсказки", Toast.LENGTH_SHORT).show()
                }
            }) { Text("Очистить") } }, dismissButton = { TextButton(onClick = { clearing = false }) { Text("Отмена") } })
    }
    companion object {
        internal const val OPEN_SETTINGS = "ru.govorun.keyboard.action.OPEN_SETTINGS"
        internal const val EXTRA_TOOLBAR = "keyboard_toolbar"
        internal const val EXTRA_PROOFREADING = "keyboard_proofreading"
    }
}
