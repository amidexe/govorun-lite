package com.govorun.lite.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.GearSix
import com.adamglin.phosphoricons.regular.Keyboard
import com.adamglin.phosphoricons.regular.Microphone
import com.adamglin.phosphoricons.regular.Ghost
import com.adamglin.phosphoricons.regular.Sparkle
import com.govorun.lite.R
import com.govorun.lite.model.settings.SettingsChange
import com.govorun.lite.network.NetworkRefusal
import com.govorun.lite.util.DictationSurface
import com.product.ui.FeedCard
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsDestination
import com.product.ui.SettingsDestinationList
import com.product.ui.productSettingsPadding

enum class SettingsPage(val title: String) {
    DICTATION("Диктовка"),
    IMPROVEMENT("Улучшение текста"),
    APPLICATION("Приложение"),
}

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    initialPage: SettingsPage? = null,
    openNetwork: Boolean = false,
    networkRefusal: NetworkRefusal? = null,
    openKeyboardAdvanced: Boolean = false,
    openAbout: Boolean = false,
    openBird: Boolean = false,
    openControls: Boolean = false,
    onEvent: (SettingsEvent) -> Unit,
) {
    if (openKeyboardAdvanced) {
        KeyboardAdvancedSettings(state, onEvent)
        return
    }
    var selectedPage by rememberSaveable {
        mutableStateOf(initialPage ?: SettingsPage.APPLICATION.takeIf { openNetwork })
    }
    val listState = key(selectedPage) { rememberLazyListState() }
    var journalOpen by rememberSaveable { mutableStateOf(false) }
    var aboutOpen by rememberSaveable { mutableStateOf(openAbout) }
    var additionalOpen by rememberSaveable { mutableStateOf(false) }
    var birdPage by rememberSaveable {
        mutableStateOf(when {
            openControls -> BirdSettingsPage.CONTROLS
            openBird -> BirdSettingsPage.APPEARANCE
            else -> null
        })
    }
    var controlsFromDictation by rememberSaveable { mutableStateOf(false) }
    val overlayMode = state.dictationSurface != DictationSurface.KEYBOARD
    birdPage?.takeIf { overlayMode || it == BirdSettingsPage.CONTROLS }?.let { page ->
        val back: () -> Unit = {
            if (openControls || openBird && page == BirdSettingsPage.APPEARANCE) onEvent(SettingsEvent.Back)
            else {
                birdPage = BirdSettingsPage.APPEARANCE.takeIf {
                    overlayMode && page != BirdSettingsPage.APPEARANCE && !controlsFromDictation
                }
                controlsFromDictation = false
            }
        }
        BackHandler(onBack = back)
        BirdSettingsScaffold(page, state, back, onEvent, onOpen = { birdPage = it })
        return
    }

    if (additionalOpen && state.additionalFeaturesEnabled) {
        BackHandler { additionalOpen = false }
        AdditionalSettings(state, onBack = { additionalOpen = false }, onEvent = onEvent)
        return
    }

    if (aboutOpen) {
        val back: () -> Unit = {
            if (openAbout) onEvent(SettingsEvent.Back) else aboutOpen = false
        }
        BackHandler(onBack = back)
        ProjectAboutScreen(state, onBack = back, onOpenAdditional = { additionalOpen = true }, onEvent = onEvent)
        return
    }

    if (journalOpen) {
        BackHandler { journalOpen = false }
        JournalScreen(state, onBack = { journalOpen = false }, onEvent = onEvent)
        return
    }

    val page = selectedPage
    if (page == SettingsPage.IMPROVEMENT) {
        // Older shortcuts may still enter through SettingsActivity.
        androidx.compose.runtime.LaunchedEffect(Unit) {
            onEvent(SettingsEvent.OpenStylization)
            if (initialPage == page) onEvent(SettingsEvent.Back) else selectedPage = null
        }
        return
    }
    val back: () -> Unit = {
        if (page == null || openNetwork || initialPage == page) onEvent(SettingsEvent.Back) else selectedPage = null
    }
    BackHandler(enabled = page != null, onBack = back)
    ProductSettingsScaffold(title = page?.title ?: "Настройки Говоруна", onBack = back) { insets ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = productSettingsPadding(),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            if (state.storageUnavailable) item { SettingsStorageWarning() }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap)) {
                    when (page) {
                        null -> SettingsIndex(state, onSelect = { selectedPage = it },
                            onOpenAdditional = { additionalOpen = true }, onEvent = onEvent)
                        SettingsPage.DICTATION -> DictationSettings(state, onEvent, onOpenBirdPage = {
                            controlsFromDictation = it == BirdSettingsPage.CONTROLS
                            birdPage = it
                        })
                        SettingsPage.IMPROVEMENT -> Unit
                        SettingsPage.APPLICATION -> ApplicationSettings(state, openAbout = { aboutOpen = true },
                            openAdditional = { additionalOpen = true },
                            openNetwork = openNetwork, networkRefusal = networkRefusal) {
                            when (it) {
                                SettingsEvent.OpenJournal -> journalOpen = true
                                else -> onEvent(it)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsIndex(
    state: SettingsUiState,
    onSelect: (SettingsPage) -> Unit,
    onOpenAdditional: () -> Unit,
    onEvent: (SettingsEvent) -> Unit,
) {
    val additionalTitle = stringResource(R.string.additional_settings_title)
    SettingsDestinationList(buildList {
        add(
            SettingsDestination(
                icon = PhosphorIcons.Regular.Microphone,
                title = SettingsPage.DICTATION.title,
                summary = "Способ, управление, распознавание и словарь",
                onClick = { onSelect(SettingsPage.DICTATION) },
            )
        )
        add(
            SettingsDestination(
                icon = PhosphorIcons.Regular.Keyboard,
                title = "Клавиатура",
                summary = "Внешний вид, набор и панель",
                onClick = { onEvent(SettingsEvent.OpenKeyboardSettings) },
            )
        )
        add(
            SettingsDestination(
                icon = if (state.selfHosted) PhosphorIcons.Regular.Ghost else PhosphorIcons.Regular.Sparkle,
                title = SettingsPage.IMPROVEMENT.title,
                summary = "Стили, правила приложений и свой сервер",
                onClick = { onEvent(SettingsEvent.OpenStylization) },
            )
        )
        add(
            SettingsDestination(
                icon = PhosphorIcons.Regular.GearSix,
                title = SettingsPage.APPLICATION.title,
                summary = "Сеть, оформление и справка",
                onClick = { onSelect(SettingsPage.APPLICATION) },
            )
        )
        if (state.additionalFeaturesEnabled) add(
            SettingsDestination(
                icon = PhosphorIcons.Regular.GearSix,
                title = additionalTitle,
                onClick = onOpenAdditional,
            )
        )
    })
}

@Composable
private fun BirdSettingsScaffold(
    page: BirdSettingsPage,
    state: SettingsUiState,
    onBack: () -> Unit,
    onEvent: (SettingsEvent) -> Unit,
    onOpen: (BirdSettingsPage) -> Unit,
) {
    val showPreview = page == BirdSettingsPage.APPEARANCE
    val pinPreview = showPreview && LocalConfiguration.current.screenHeightDp >= 560
    ProductSettingsScaffold(title = page.title, onBack = onBack) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            if (pinPreview) {
                Column(Modifier.padding(
                    start = ProductTokens.Spacing.Section,
                    end = ProductTokens.Spacing.Section,
                    top = ProductTokens.Spacing.Lg,
                )) { BubblePreview(state) }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = productSettingsPadding(),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
            ) {
                if (state.storageUnavailable) item { SettingsStorageWarning() }
                if (showPreview && !pinPreview) item { BubblePreview(state) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap)) {
                        BirdSettingsDetails(page, state, onEvent, onOpen)
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyboardAdvancedSettings(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    ProductSettingsScaffold(title = "Поиск и кнопка громкости", onBack = { onEvent(SettingsEvent.Back) }) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = productSettingsPadding(),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
        ) {
            if (state.storageUnavailable) item { SettingsStorageWarning() }
            item {
                SettingsSection("Поведение панели") {
                    if (state.volumeKey) {
                        SettingsSwitchRow(
                            title = "Компактная панель при удержании",
                            summary = "При диктовке кнопкой уменьшения громкости",
                            checked = state.compactOnVolumeHold,
                            onCheckedChange = { onEvent(SettingsEvent.SetCompactOnVolumeHold(it)) },
                        )
                        SettingsDivider()
                    }
                    SettingsSwitchRow(
                        title = "Полная клавиатура в поиске",
                        summary = "Открывать полную раскладку в поиске и адресных строках. В других полях сохранять последний выбранный вид.",
                        checked = state.fullKeyboardInSearch,
                        onCheckedChange = { onEvent(SettingsEvent.SetFullKeyboardInSearch(it)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsStorageWarning() {
    FeedCard {
        Text("Настройки сейчас не сохраняются: не удалось открыть хранилище. Диктовка работает.",
            modifier = Modifier.padding(ProductTokens.Spacing.Section), style = MaterialTheme.typography.bodyMedium)
    }
}
