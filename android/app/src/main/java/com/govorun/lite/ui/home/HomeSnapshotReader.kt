package com.govorun.lite.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.dailyStyleUsagePercent
import com.govorun.lite.account.officialStyleSelected
import com.govorun.lite.account.stylePauseMessage
import com.govorun.lite.account.connectionMessage
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.stats.StatsStore
import com.govorun.lite.stylization.CustomStylePresets
import com.govorun.lite.stylization.SelfHostedStylePresets
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.stylization.StylizationStylePreferences
import com.govorun.lite.stylization.StylizationTerms
import com.govorun.lite.stylization.StyleProcessingFeedback
import com.govorun.lite.stylization.styleProcessingPresentation
import com.govorun.lite.diagnostics.AppLifecycleDiagnostics
import com.govorun.lite.ui.ProductNotice
import com.govorun.lite.ui.onboarding.onboardingTrialAvailable
import com.govorun.lite.util.AccessibilityHelper
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.DictationSurfaceSettings.KeyboardSelection
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.VolumeKeyPrefs
import com.govorun.lite.util.XiaomiShell
import java.time.LocalDate

/**
 * Android-backed snapshot boundary for the Compose home screen.
 *
 * It deliberately reuses the 1.x stores instead of introducing a second
 * preferences schema. The class only reads; mutations stay in MainActivity.
 */
class HomeSnapshotReader(context: Context) {
    private val appContext = context.applicationContext

    fun read(justFinished: Boolean): HomeUiState {
        val microphoneReady = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val accessibilityEnabled = AccessibilityHelper.isLiteServiceEnabled(appContext)
        // The in-process connection flag is the only reliable sign of a live bird:
        // MIUI/HyperOS keep the service switched on after unloading its process.
        val accessibilityReady = AccessibilityHelper.isLiteServiceOperational(appContext) &&
            AppLifecycleDiagnostics.serviceConnected.value
        val shortcutEnabled = AccessibilityHelper.isLiteShortcutEnabled(appContext)
        val batteryReady = (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.isIgnoringBatteryOptimizations(appContext.packageName) == true
        val keyboard = DictationSurfaceSettings.keyboardSelection(appContext)
        val surface = DictationSurfaceSettings.current(appContext, keyboard)
        val needsChoice = DictationSurfaceSettings.needsChoice(appContext, surface, accessibilityEnabled)
        val keyboardMode = surface == DictationSurface.KEYBOARD
        val keyboardReady = keyboard == KeyboardSelection.GOVORUN
        val birdKeyboardReady = keyboard == KeyboardSelection.OTHER
        val birdReady = !keyboardMode && !needsChoice && birdKeyboardReady && accessibilityReady && !shortcutEnabled
        val typingOnly = keyboardMode && !microphoneReady && HomePreferences.microphoneDeferred(appContext)
        val ready = microphoneReady && (keyboardReady || birdReady) || typingOnly && keyboardReady

        val issues = buildList {
            if (!microphoneReady && !typingOnly) add(SetupIssue.MICROPHONE)
            if (needsChoice) add(SetupIssue.CHOOSE_SURFACE)
            if (keyboardMode && !keyboardReady) {
                add(if (DictationSurfaceSettings.keyboardEnabled(appContext)) SetupIssue.KEYBOARD else SetupIssue.ENABLE_KEYBOARD)
            }
            if (!keyboardMode && !needsChoice) {
                if (!birdKeyboardReady) add(SetupIssue.OTHER_KEYBOARD)
                if (!accessibilityEnabled) add(SetupIssue.ACCESSIBILITY)
                if (accessibilityEnabled && !accessibilityReady) {
                    add(SetupIssue.ACCESSIBILITY_RESTART)
                    if (XiaomiShell.detected) add(SetupIssue.AUTOSTART)
                }
                if (accessibilityReady && shortcutEnabled) add(SetupIssue.ACCESSIBILITY_SHORTCUT)
                if (!batteryReady) add(SetupIssue.BATTERY)
            }
        }
        val headline = when {
            typingOnly && keyboardReady -> "Клавиатура готова"
            justFinished && ready -> "Всё готово"
            ready -> "Говорите свободно"
            else -> "Завершите настройку"
        }
        val supporting = when {
            typingOnly && keyboardReady -> "Для диктовки нажмите на птичку и разрешите микрофон"
            justFinished && keyboardReady && ready -> "Птичка уже на клавиатуре"
            justFinished && ready -> "Говорун уже ждёт рядом с клавиатурой"
            ready -> "Текст появляется там, где стоит курсор"
            else -> "Исправьте пункты ниже — займёт меньше минуты"
        }

        val accountState = GovorunAccountRepository.state.value
        val hasStylizationConsent = Prefs.hasStylizationConsent(
            appContext,
            StylizationTerms.CURRENT_VERSION,
        )
        val selfHosted = StylizationServerPreferences.mode(appContext) ==
            StylizationServerMode.SELF_HOSTED
        val networkRefusal = accountState.networkRefusal.takeUnless { accountState.networkAvailable }
        val feedback = StyleProcessingFeedback.snapshot(accountState.sessionGeneration, selfHosted)
        val feedbackMessage = if (feedback.phase == StyleProcessingFeedback.Phase.PROCESSING)
            "Улучшаем текст…" else feedback.failureMessage
        val ownServer = if (selfHosted) {
            val settings = StylizationServerPreferences.settings(appContext)
            val canEnable = settings.isComplete && settings.hasConsent &&
                StylizationServerPreferences.resolvedPrompt(appContext) != null
            val enabled = canEnable && StylizationServerPreferences.stylizationEnabled(appContext)
            StylizationOfferState(
                selfHosted = true, enabled = enabled, canEnableDirectly = canEnable,
                hasOwnGeneralPrompt = settings.generalPrompt.isNotBlank(),
                networkRefusal = networkRefusal, processingMessage = feedbackMessage.takeIf { enabled },
                processingFailed = feedback.phase == StyleProcessingFeedback.Phase.FAILED,
                processingRevision = feedback.revision,
                customStyles = SelfHostedStylePresets.list(appContext),
                activeCustomStyleId = StylizationServerPreferences.selectedStyle(appContext)
                    .takeIf { it.startsWith("custom:") }?.removePrefix("custom:"),
            )
        } else null
        val styleSelected = officialStyleSelected(
            Prefs.isStylizationEnabled(appContext), accountState,
        )
        val selectedStyleOptions = StylizationStylePreferences.optionsForSelected(appContext)
        val access = homeAccessPresentation(accountState)
        val connectionProblem = accountState.connectionMessage.takeIf { accountState.signedIn }
        val accessVisible = selfHosted || accountState.available || access.active || styleSelected
        val termsRequired = requiresOnlineTermsAction(
            selfHosted = selfHosted,
            officialStyleSelected = styleSelected,
            localCurrentTermsAccepted = hasStylizationConsent,
            account = accountState,
        )
        val pauseMessage = if (!selfHosted && styleSelected && !termsRequired)
            accountState.stylePauseMessage else null
        val processing = accountState.styleProcessingPresentation()
        val lastDictation = com.govorun.lite.service.LastDictation.peek(appContext)
        val statistics = statisticsState(accountState.signedIn)
        val improvementPending = !selfHosted && HomePreferences.improvementIntroductionPending(appContext)
        return HomeUiState(
            newProducts = ProductNotice.unseen(appContext),
            ready = ready,
            microphoneDeferred = typingOnly,
            keyboardReady = keyboardReady,
            volumeKeyUnavailable = keyboardMode && VolumeKeyPrefs.isEnabled(appContext) &&
                !(accessibilityEnabled && AppLifecycleDiagnostics.serviceConnected.value),
            showKeyboardIntro = HomePreferences.keyboardIntroVisible(appContext),
            improvementIntroductionPending = improvementPending,
            improvementTrialAvailable = improvementPending && onboardingTrialAvailable(appContext, accountState, upgrading = true),
            dictationSurface = surface,
            headline = headline,
            supportingText = supporting,
            issues = issues,
            statistics = statistics,
            echoNoticeAvailable = ready && !improvementPending && ProductNotice.echoAvailable(appContext, statistics.input),
            desktopNoticeAvailable = ProductNotice.desktopAvailable(appContext, statistics.input),
            lastDictation = lastDictation?.text,
            lastDictationOriginal = lastDictation?.original,
            dictionary = DictionarySummaryState(
                enabled = Prefs.isDictionaryEnabled(appContext),
                visible = HomePreferences.showDictionaryOnHome(appContext),
            ),
            ownServer = ownServer,
            stylization = StylizationOfferState(
                networkRefusal = networkRefusal,
                signedIn = accountState.signedIn,
                visible = shouldShowOnlineAccessOnHome(ready, accessVisible),
                starterAvailable = accountState.starterGrant.eligible,
                pauseMessage = pauseMessage,
                accessLabel = if (termsRequired) "Чтобы улучшение текста снова работало" else access.label,
                actionEnabled = (selfHosted && !accountState.signedIn) || connectionProblem != null ||
                    termsRequired || accountState.available || styleSelected,
                retryConnection = connectionProblem != null,
                accessActive = access.active || (selfHosted && accountState.hasEntitlement),
                // A day's limit pauses the improvement, not the person's choice: the chosen style stays chosen.
                enabled = styleSelected && !termsRequired,
                processingReady = !selfHosted && processing.ready && connectionProblem == null,
                processingMessage = if (!selfHosted && styleSelected && !termsRequired && pauseMessage == null)
                    feedbackMessage ?: processing.message else null,
                processingFailed = !selfHosted && feedback.phase == StyleProcessingFeedback.Phase.FAILED,
                processingRevision = feedback.revision,
                termsRequired = termsRequired,
                canEnableDirectly = !selfHosted && connectionProblem == null && accountState.hasOfficialAccess &&
                    hasStylizationConsent && pauseMessage == null &&
                    com.govorun.lite.util.RecordingModePrefs.read(appContext) ==
                        com.govorun.lite.util.RecordingModePrefs.REPEAT_TAP,
                customStyles = CustomStylePresets.list(appContext),
                canCreateCustomStyle = CustomStylePresets.canCreate(appContext),
                activeCustomStyleId = CustomStylePresets.activeId(appContext),
                selectedStyle = TextStyle.fromApiId(Prefs.getStylizationStyle(appContext)),
                actionTitle = if (termsRequired) "Принять" else access.actionTitle,
                emojiEnabled = selectedStyleOptions.resolvedEmojiMode.enabled,
            ),
            account = AccountSummaryState(
                available = accountState.available,
                signedIn = accountState.signedIn,
                displayName = accountState.displayName,
                hasOfficialAccess = accountState.hasEntitlement,
                dailyStyleUsagePercent = accountState.dailyStyleUsagePercent(),
                syncing = accountState.syncing,
                syncDecisionPending = accountState.signedIn && accountState.dataSyncMode ==
                    com.govorun.lite.account.AccountDataSyncMode.PENDING,
            ),
        )
    }

    private fun statisticsState(signedIn: Boolean): StatisticsState {
        val input = try {
            com.govorun.lite.stats.InputStatisticsStore.get(appContext).history()
        } catch (_: android.database.SQLException) {
            com.govorun.lite.stats.InputHistory()
        }
        val cloud = if (signedIn) GovorunAccountRepository.cloudDays() else emptyList()
		val cloudTotal = if (signedIn) GovorunAccountRepository.cloudTotal() else null
        if (cloud.isEmpty() && cloudTotal == null) {
            return StatisticsState(
                input = input,
                wordsToday = StatsStore.getWordsToday(appContext),
                wordsTotal = StatsStore.getWords(appContext),
                voiceSeconds = StatsStore.getSeconds(appContext),
                wordHistory = StatsStore.getWordHistory(appContext, days = 14),
                voiceSecondHistory = StatsStore.getSecondHistory(appContext, days = 14),
            )
        }
        val byDate = cloud.associateBy { it.date }
        val today = LocalDate.now()
        val dates = (13 downTo 0).map { today.minusDays(it.toLong()).toString() }
        return StatisticsState(
            input = input,
            hasAccountVoice = true,
            deviceWordHistory = StatsStore.getWordHistory(appContext, days = 7),
            wordsToday = byDate[today.toString()]?.words ?: 0,
			wordsTotal = cloudTotal?.words ?: StatsStore.getWords(appContext),
			voiceSeconds = cloudTotal?.speechSeconds ?: StatsStore.getSeconds(appContext),
            wordHistory = dates.map { byDate[it]?.words ?: 0 },
            voiceSecondHistory = dates.map { byDate[it]?.speechSeconds ?: 0 },
        )
    }
}
