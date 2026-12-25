package com.govorun.lite.ui.home

import kotlinx.coroutines.flow.first
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.GearSix
import com.adamglin.phosphoricons.regular.GameController
import com.adamglin.phosphoricons.regular.BookOpenText
import com.adamglin.phosphoricons.regular.ChatCircle
import com.adamglin.phosphoricons.regular.Waveform
import com.adamglin.phosphoricons.regular.Laptop
import com.adamglin.phosphoricons.regular.Keyboard
import com.adamglin.phosphoricons.regular.Microphone
import com.adamglin.phosphoricons.regular.Ghost
import com.adamglin.phosphoricons.regular.Sparkle
import com.govorun.lite.R
import com.govorun.lite.account.Announcement
import com.govorun.lite.stylization.InlineStylizationConsentCard
import com.govorun.lite.stylization.hasInlineStylizationConsent
import com.govorun.lite.stylization.titleRes
import com.govorun.lite.ui.SubscriptionPaymentAlert
import com.govorun.lite.ui.settings.SettingsPage
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.util.HomePreferences
import com.product.ui.SettingsMessageCard
import com.product.ui.ProductScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.SettingsLinkRow
import com.product.ui.productScreenPadding

private const val KEYBOARD_BENEFIT = "На клавиатуре Говоруна можно диктовать, набирать слова свайпом и редактировать написанное."

@Composable
internal fun SettingsHome(
    state: HomeUiState,
    payment: SubscriptionPaymentAlert?,
    notification: (@Composable () -> Unit)?,
    announcement: Announcement?,
    closeAnnouncement: (String) -> Unit,
    updateCard: (@Composable () -> Unit)?,
    networkRequest: Int,
    servicePaused: Boolean,
    onReturnToEditor: (() -> Unit)?,
    onEvent: (HomeEvent) -> Unit,
) {
    var statisticsOpen by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var handledNetworkRequest by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(networkRequest) {
        if (networkRequest > handledNetworkRequest) {
            handledNetworkRequest = networkRequest
            onEvent(HomeEvent.OpenNetwork())
        }
    }
    if (statisticsOpen) {
        BackHandler { statisticsOpen = false }
        StatisticsScreen(state, { statisticsOpen = false }, onEvent)
        return
    }
    val context = LocalContext.current
    val deviceHistory = state.statistics.deviceWordHistory ?: state.statistics.wordHistory
    val eligibleForReview = deviceHistory.takeLast(7).count { it > 0L } >= 3
    var invite by rememberSaveable(eligibleForReview) {
        mutableStateOf(eligibleForReview && !HomePreferences.reviewInviteSeen(context))
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        if (HomePreferences.reviewInviteSeen(context)) invite = false
        onPauseOrDispose { }
    }
    val consentVisible = hasInlineStylizationConsent()
    val accessOffer = state.stylization.homeCard == HomeStylizationCard.ACCESS_SETUP && !consentVisible &&
        !(state.stylization.isTrialInvitation && (!state.improvementIntroductionPending || state.stylization.enabled))
    val repair = state.issues.firstOrNull { it == SetupIssue.MICROPHONE }
        ?: state.issues.firstOrNull { it != SetupIssue.BATTERY && it != SetupIssue.AUTOSTART }
    val offer = state.ownServer ?: state.stylization
    val showFailure = offer.processingFailed && !offer.processingMessage.isNullOrBlank() &&
        offer.networkRefusal == null && (!servicePaused || offer.selfHosted)
    val showImprovement = state.offerImprovementTrial || state.showImprovementGuidance && !servicePaused
    var closedNews by rememberSaveable(state.statistics.input.today.toEpochDay()) { mutableStateOf(false) }
    val newsAvailable = state.ready && !accessOffer && !closedNews && repair == null && !consentVisible && payment == null &&
        !state.offerUpgradeKeyboard && !showImprovement && !state.stylization.termsRequired && !showFailure &&
        updateCard == null && notification == null
    BackHandler(enabled = onReturnToEditor != null) { onReturnToEditor?.invoke() }
    ProductScaffold(title = "Говорун", onBack = onReturnToEditor, trailingAction = {
        TodayInputMetric(state.statistics) { statisticsOpen = true }
        HomeAccountAction(state.account) { onEvent(HomeEvent.OpenAccount) }
    }) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), state = listState, contentPadding = productScreenPadding(),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
            if (state.offerUpgradeKeyboard) item("keyboard-intro") {
                SettingsMessageCard(PhosphorIcons.Regular.Keyboard, "Попробуйте клавиатуру Говоруна") {
                    Text(KEYBOARD_BENEFIT, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { onEvent(HomeEvent.OpenUpgradeSetup) }) { Text("Выбрать способ ввода") }
                }
            }
            when {
                consentVisible -> item("consent") { InlineStylizationConsentCard() }
                repair != null && (!state.offerUpgradeKeyboard || repair == SetupIssue.MICROPHONE) ->
                    item("repair") { HomeRepairStep(repair, onEvent) }
                payment != null -> item("billing") { PaymentAlertCard(payment, onEvent) }
                state.offerUpgradeKeyboard -> Unit
                showFailure -> item("style-error") { StyleFailure(offer, servicePaused && !offer.selfHosted, onEvent) }
                showImprovement -> {
                    item("improvement") {
                        val title = if (state.offerImprovementTrial) "Попробуйте улучшение текста" else "Улучшение текста"
                        SettingsMessageCard(PhosphorIcons.Regular.Sparkle, title) {
                            Text(if (state.offerImprovementTrial)
                                "Говорун уберёт повторы и оговорки и оформит диктовку как связный текст."
                                else "Нажмите птичку, продиктуйте пару предложений и нажмите ещё раз. Говорун вставит улучшенный текст.")
                            if (state.offerImprovementTrial) Button(onClick = { onEvent(state.stylization.styleSetupEvent) }) {
                                Text(if (state.stylization.signedIn) "Попробовать улучшение" else "Войти и попробовать")
                            }
                        }
                    }
                    if (updateCard != null) item("update") { updateCard() }
                }
                accessOffer -> item("access") { SubscriptionCard(state.stylization, onEvent) }
                updateCard != null && state.ready -> item("update") { updateCard() }
                notification != null -> item("notifications") { notification() }
            }
            if (newsAvailable) when {
                announcement != null -> item("announcement-" + announcement.id) {
                    HomeAnnouncementCard(announcement, onOpen = { url -> onEvent(HomeEvent.OpenLink(url)) },
                        onClose = { closedNews = true; closeAnnouncement(announcement.id) })
                }
                state.echoNoticeAvailable -> item("echo") {
                    HomeNoticeCard(
                        title = stringResource(R.string.echo_product_title),
                        text = "Запишите идею или встречу. Коснитесь слова в расшифровке, чтобы послушать запись с этого места.",
                        icon = PhosphorIcons.Regular.Waveform,
                        action = "Посмотреть Эхо",
                        onAction = { onEvent(HomeEvent.OpenEcho) },
                        onClose = { closedNews = true; onEvent(HomeEvent.DismissEchoNotice) },
                    )
                }
                state.desktopNoticeAvailable -> item("desktop") {
                    HomeNoticeCard(
                        title = "Говорун на компьютере",
                        text = "На macOS и Windows тоже можно диктовать письма, сообщения и заметки.",
                        icon = PhosphorIcons.Regular.Laptop,
                        action = "Посмотреть версии",
                        onAction = { onEvent(HomeEvent.OpenDesktopVersions) },
                        onClose = { closedNews = true; onEvent(HomeEvent.DismissDesktopNotice) },
                    )
                }
                invite -> item("review") {
                    LaunchedEffect(Unit) {
                        androidx.compose.runtime.snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == "review" } }
                            .first { it }
                        HomePreferences.markReviewInviteSeen(context)
                    }
                    val dismiss = { HomePreferences.markReviewInviteSeen(context); invite = false }
                    HomeNoticeCard(
                        title = "Как вам диктовка в Говоруне?", text = "", icon = PhosphorIcons.Regular.ChatCircle,
                        action = "Оставить отзыв", onAction = { dismiss(); onEvent(HomeEvent.OpenReview) },
                        onClose = dismiss,
                    )
                }
            }
            state.lastDictation?.let { item("recent") { RecentDictation(it, state.lastDictationOriginal) } }
            if (shouldShowDictionaryCard(state.dictionary)) item("dictionary") {
                com.product.ui.SettingsSection {
                    SettingsLinkRow(PhosphorIcons.Regular.BookOpenText, stringResource(R.string.dict_title),
                        value = dictionaryStatusLabel(state.dictionary), onClick = { onEvent(HomeEvent.OpenDictionary) })
                }
            }
            if (state.showTypingGame) {
                item("typing-game") {
                    com.product.ui.SettingsSection {
                        SettingsLinkRow(PhosphorIcons.Regular.GameController, "Тренажёр печати",
                            summary = "Башня слов", onClick = { onEvent(HomeEvent.OpenTypingGame) })
                    }
                }
            }
            item("sections") {
                Column(Modifier.padding(top = ProductTokens.Settings.GroupGap)) {
                    Text("Настройки", Modifier.padding(start = ProductTokens.Spacing.Lg, bottom = ProductTokens.Spacing.Lg)
                        .semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface)
                    HomeSettingsSections(state, onEvent)
                }
            }
        }
    }
}

@Composable
private fun HomeSettingsSections(state: HomeUiState, onEvent: (HomeEvent) -> Unit) {
    val openImprovement = { onEvent(HomeEvent.OpenSection(SettingsPage.IMPROVEMENT)) }
    val needsChoice = SetupIssue.CHOOSE_SURFACE in state.issues
    SettingsCells(if (needsChoice) 3 else 4) { index ->
        when (if (needsChoice && index == 2) 3 else index) {
            0 -> {
                val style = state.ownServer ?: state.stylization
                val name = when {
                    style.selfHosted -> style.selfHostedStyleTitle
                    else -> style.customStyles.firstOrNull { style.selectedStyle == TextStyle.CUSTOM &&
                        it.id == style.activeCustomStyleId }?.name ?: stringResource(style.selectedStyle.titleRes)
                }
                val icon = if (style.selfHosted) PhosphorIcons.Regular.Ghost
                    else ImageVector.vectorResource(com.product.ui.R.drawable.ic_keyboard_text_official)
                val summary = when {
                    style.enabled -> "Автоматически · $name"
                    style.selfHosted || style.accessActive -> "Вручную"
                    !style.signedIn -> "Требуется вход"
                    else -> "Получить доступ"
                }
                SettingsLinkRow(icon, SettingsPage.IMPROVEMENT.title, summary = summary, onClick = openImprovement)
            }
            1 -> SettingsLinkRow(PhosphorIcons.Regular.Microphone, "Диктовка",
                summary = when {
                    state.microphoneDeferred -> "Микрофон можно включить на клавиатуре"
                    state.volumeKeyUnavailable -> "Удержание кнопки громкости недоступно"
                    else -> null
                },
                onClick = { onEvent(HomeEvent.OpenSection(SettingsPage.DICTATION)) })
            2 -> if (state.dictationSurface == DictationSurface.KEYBOARD) {
                SettingsLinkRow(PhosphorIcons.Regular.Keyboard, "Клавиатура", onClick = { onEvent(HomeEvent.OpenKeyboard) })
            } else SettingsLinkRow(ImageVector.vectorResource(R.drawable.ic_bird_24), "Птичка", onClick = { onEvent(HomeEvent.OpenBird) })
            3 -> SettingsLinkRow(PhosphorIcons.Regular.GearSix, "Приложение",
                onClick = { onEvent(HomeEvent.OpenSection(SettingsPage.APPLICATION)) })
        }
    }
}

@Composable
private fun StatisticsScreen(state: HomeUiState, back: () -> Unit, onEvent: (HomeEvent) -> Unit) {
    var sync by rememberSaveable { mutableStateOf(false) }
    InputStatisticsScreen(state.statistics, back, if (state.account.syncDecisionPending) ({ sync = true }) else null)
    StatisticsSyncDecision(state.account.syncDecisionPending && sync, { sync = false }, onEvent)
}
