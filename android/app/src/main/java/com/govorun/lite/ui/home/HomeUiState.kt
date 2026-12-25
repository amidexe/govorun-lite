package com.govorun.lite.ui.home

import com.govorun.lite.account.AccountState
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.network.NetworkRefusal
import com.govorun.lite.util.DictationSurface

data class HomeUiState(
    val ready: Boolean,
    val headline: String,
    val supportingText: String,
    val issues: List<SetupIssue>,
    val statistics: StatisticsState,
    val dictionary: DictionarySummaryState = DictionarySummaryState(),
    val stylization: StylizationOfferState,
    val ownServer: StylizationOfferState? = null,
    val account: AccountSummaryState,
    val lastDictation: String? = null,
    val lastDictationOriginal: String? = null,
    val showKeyboardIntro: Boolean = false,
    val improvementTrialAvailable: Boolean = false,
    val improvementIntroductionPending: Boolean = false,
    val newProducts: Boolean = false,
    val desktopNoticeAvailable: Boolean = false,
    val echoNoticeAvailable: Boolean = false,
    val microphoneDeferred: Boolean = false,
    val keyboardReady: Boolean = false,
    val volumeKeyUnavailable: Boolean = false,
    val dictationSurface: DictationSurface? = null,
) {
    internal val offerUpgradeKeyboard get() = showKeyboardIntro && !keyboardReady && dictationSurface == DictationSurface.BIRD
    internal val offerImprovementTrial get() = ready && improvementIntroductionPending && improvementTrialAvailable && !stylization.enabled
    internal val showImprovementGuidance get() = ready && improvementIntroductionPending && stylization.readyForProcessing

    internal val onboardingImprovementAction: HomeEvent?
        get() = stylization.takeIf {
            ready && ownServer == null && it.homeCard == HomeStylizationCard.ACCESS_SETUP &&
                it.actionEnabled && it.networkRefusal == null && !it.enabled && !it.retryConnection &&
                (!it.signedIn || it.starterAvailable)
        }?.accessEvent

    companion object {
        fun loading() = HomeUiState(
            ready = false,
            headline = "Говорун",
            supportingText = "Проверяем готовность…",
            issues = emptyList(),
            statistics = StatisticsState(),
            stylization = StylizationOfferState(),
            account = AccountSummaryState(),
        )
    }
}

data class StatisticsState(
    val wordsToday: Long = 0,
    val wordsTotal: Long = 0,
    val voiceSeconds: Long = 0,
    val wordHistory: List<Long> = List(14) { 0L },
    val voiceSecondHistory: List<Long> = List(14) { 0L },
    val input: com.govorun.lite.stats.InputHistory = com.govorun.lite.stats.InputHistory(),
    val hasAccountVoice: Boolean = false,
    // Account charts can include dictation from other devices.
    val deviceWordHistory: List<Long>? = null,
)

data class DictionarySummaryState(
    val enabled: Boolean = false,
    val visible: Boolean = false,
)

internal fun shouldShowDictionaryCard(state: DictionarySummaryState): Boolean = state.visible

internal fun dictionaryStatusLabel(state: DictionarySummaryState): String =
    if (state.enabled) "Включён" else "Выключен"

data class StylizationOfferState(
    val signedIn: Boolean = false,
    val retryConnection: Boolean = false,
    val networkRefusal: NetworkRefusal? = null,
    val pauseMessage: String? = null,
    val visible: Boolean = false,
    val accessLabel: String = "Улучшение текста",
    val actionEnabled: Boolean = false,
    val accessActive: Boolean = false,
    val starterAvailable: Boolean = false,
    val enabled: Boolean = false,
    val processingReady: Boolean = false,
    val processingMessage: String? = null,
    val processingFailed: Boolean = false,
    val processingRevision: Long = 0,
    val termsRequired: Boolean = false,
    val canEnableDirectly: Boolean = false,
    val selfHosted: Boolean = false,
    val hasOwnGeneralPrompt: Boolean = false,
    val customStyles: List<CustomStylePreset> = emptyList(),
    val canCreateCustomStyle: Boolean = false,
    val activeCustomStyleId: String? = null,
    val selectedStyle: TextStyle = TextStyle.FORMAL,
    val actionTitle: String = "Настроить",
    val emojiEnabled: Boolean = false,
) {
    val selfHostedStyleTitle: String
        get() = customStyles.firstOrNull { it.id == activeCustomStyleId }?.name
            ?: if (hasOwnGeneralPrompt) "Общий промпт" else "Добавьте свой промпт"
    val readyForProcessing: Boolean
        get() = enabled && (selfHosted || processingReady) && pauseMessage == null && !termsRequired

    val isTrialInvitation: Boolean get() = !termsRequired && !retryConnection && networkRefusal == null && (!signedIn || starterAvailable)

    val accessEvent: HomeEvent get() = when {
        retryConnection && signedIn -> HomeEvent.RetryConnection
        termsRequired -> HomeEvent.RequestStylizationConsent
        !signedIn -> HomeEvent.StartStylization
        starterAvailable -> HomeEvent.RequestStylizationConsent
        else -> HomeEvent.OpenSubscription
    }
    val styleSetupEvent: HomeEvent
        get() = if (accessActive) {
            HomeEvent.RequestStylizationConsent
        } else {
            accessEvent
        }

    val homeCard: HomeStylizationCard
        get() = when {
            !visible -> HomeStylizationCard.HIDDEN
            termsRequired -> HomeStylizationCard.ACCESS_SETUP
            accessActive -> HomeStylizationCard.STYLE_PICKER
            else -> HomeStylizationCard.ACCESS_SETUP
        }
}

enum class HomeStylizationCard {
    HIDDEN,
    ACCESS_SETUP,
    STYLE_PICKER,
}

internal fun shouldShowStarterGuidance(account: AccountState, locallyDismissed: Boolean): Boolean =
    !locallyDismissed && account.signedIn && account.styleAccess.type == "starter" &&
        account.hasEntitlement

internal fun typingGameAvailable(signedIn: Boolean, keyboardReady: Boolean) = signedIn && keyboardReady

internal val HomeUiState.showTypingGame: Boolean
    get() = typingGameAvailable(account.signedIn, keyboardReady)

data class AccountSummaryState(
    val available: Boolean = false,
    val signedIn: Boolean = false,
    val displayName: String = "",
    val hasOfficialAccess: Boolean = false,
    val syncing: Boolean = false,
    val syncDecisionPending: Boolean = false,
    val dailyStyleUsagePercent: Int? = null,
)

enum class SetupIssue {
    CHOOSE_SURFACE,
    ENABLE_KEYBOARD,
    MICROPHONE,
    KEYBOARD,
    OTHER_KEYBOARD,
    ACCESSIBILITY,
    ACCESSIBILITY_RESTART,
    AUTOSTART,
    ACCESSIBILITY_SHORTCUT,
    BATTERY,
}

sealed interface HomeEvent {
    data class OpenSection(val page: com.govorun.lite.ui.settings.SettingsPage) : HomeEvent
    data object PickKeyboard : HomeEvent
    data object EnableKeyboard : HomeEvent
    data object OpenKeyboard : HomeEvent
    data object OpenBird : HomeEvent
    data class OpenNetwork(val refusal: NetworkRefusal? = null) : HomeEvent
    data object EnableOwnStyle : HomeEvent
    data object OpenUpgradeSetup : HomeEvent
    data object OpenSettings : HomeEvent
    data object OpenSubscription : HomeEvent
    data object RetryConnection : HomeEvent
    data object OpenStylization : HomeEvent
    data object RequestStylizationConsent : HomeEvent
    data object EnableStylization : HomeEvent
    data object StartStylization : HomeEvent
    data object OpenDictionary : HomeEvent
    data object DisableStylization : HomeEvent
    data object OpenAccount : HomeEvent
    data object MergeAccountData : HomeEvent
    data object KeepAccountDataLocal : HomeEvent
    data object OpenReview : HomeEvent
    data object OpenEcho : HomeEvent
    data object DismissEchoNotice : HomeEvent
    data object OpenTypingGame : HomeEvent
    data object OpenProducts : HomeEvent
    data object OpenDesktopVersions : HomeEvent
    data object DismissDesktopNotice : HomeEvent
    /** A server announcement's button: a release page or our site in the browser. */
    data class OpenLink(val url: String) : HomeEvent
    data class SetOffline(val enabled: Boolean) : HomeEvent
    data object OpenAccessibility : HomeEvent
    data object OpenDictationSurface : HomeEvent
    data object OpenAutostart : HomeEvent
    data object RepairDictation : HomeEvent
    data object RequestMicrophone : HomeEvent
    data object RequestBattery : HomeEvent
    data object DismissStarterGuidance : HomeEvent
    data class DismissStyleFeedback(val revision: Long) : HomeEvent
    data class SelectStyle(val style: TextStyle) : HomeEvent
    data class SelectCustomStyle(val id: String) : HomeEvent
    /** A null ID chooses the connection's general prompt. */
    data class SelectSelfHostedStyle(val id: String?) : HomeEvent
    data object DisableSelfHostedStylization : HomeEvent
    data object DisableOwnServer : HomeEvent
    data class SaveCustomStyle(
        val id: String?,
        val name: String,
        val instruction: String,
    ) : HomeEvent
    data class DeleteCustomStyle(val id: String) : HomeEvent
}

internal fun Long.compactNumber(): String = when {
    this < 1_000 -> toString()
    this < 1_000_000 -> {
        val value = this / 1_000.0
        if (value >= 10 || value % 1.0 == 0.0) "${value.toInt()} тыс."
        else "${String.format(java.util.Locale.forLanguageTag("ru"), "%.1f", value)} тыс."
    }
    else -> {
        val value = this / 1_000_000.0
        "${String.format(java.util.Locale.forLanguageTag("ru"), "%.1f", value)} млн"
    }
}
