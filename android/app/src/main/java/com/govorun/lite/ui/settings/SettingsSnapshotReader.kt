package com.govorun.lite.ui.settings

import android.content.Context
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.diagnostics.AppLifecycleDiagnostics
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.settings.AdditionalFeaturesPrefs
import com.govorun.lite.util.AccessibilityHelper
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.DictationSurfaceSettings.KeyboardSelection
import com.govorun.lite.util.KeyboardInputPrefs
import com.govorun.lite.util.ModelUnloadPrefs
import com.govorun.lite.util.MicrophonePrefs
import com.govorun.lite.settings.BirdClipboardPreferences
import com.govorun.lite.util.DictionaryRegexPrefs
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.VolumeKeyPrefs
import com.govorun.lite.util.RecordingModePrefs
import com.govorun.lite.util.UiAppearancePrefs
import com.govorun.lite.util.VoiceMarkerPrefs

/**
 * Read-only bridge to the existing 1.x stores. No settings are renamed or
 * copied, so an in-place RuStore update sees exactly the user's prior values.
 */
class SettingsSnapshotReader(context: Context) {
    private val appContext = context.applicationContext

    fun read(): SettingsUiState {
        val appearance = UiAppearancePrefs.read(appContext)
        val account = GovorunAccountRepository.state.value
        val birdServiceEnabled = AccessibilityHelper.isLiteServiceEnabled(appContext)
        val serviceConnected = AppLifecycleDiagnostics.serviceConnected.value
        val keyboard = DictationSurfaceSettings.keyboardSelection(appContext)
        val dictationSurface = DictationSurfaceSettings.current(appContext, keyboard)
        val needsChoice = DictationSurfaceSettings.needsChoice(appContext, dictationSurface, birdServiceEnabled)
        val network = NetworkPolicy.choice(appContext).value
        return SettingsUiState(
            storageUnavailable = com.govorun.lite.storage.GovorunPreferences.unavailable(appContext),
            themeMode = appearance.themeMode,
            dynamicColor = appearance.dynamicColor,
            bubbleSide = Prefs.getBubbleSide(appContext),
            bubbleSize = Prefs.getBubbleSize(appContext),
            bubbleAlpha = Prefs.getBubbleAlpha(appContext),
            edgeMargin = Prefs.getBubbleEdgeMargin(appContext),
            recordingAlpha = Prefs.getBubbleRecordingAlpha(appContext),
            birdColor = Prefs.getBirdColor(appContext),
            edgeMarginMax = Prefs.bubbleEdgeMarginMax(appContext),
            edgeMarginCustomized = com.govorun.lite.overlay.BubblePlacement.hasCustomMargin(appContext),
            recordingMode = RecordingModePrefs.read(appContext),
            haptics = Prefs.isHapticsEnabled(appContext),
            volumeKey = VolumeKeyPrefs.isEnabled(appContext),
            volumeDoublePress = VolumeKeyPrefs.doublePressEnabled(appContext),
            legacyBirdOptIn = DictationSurfaceSettings.legacyBirdOptIn(appContext),
            compactOnVolumeHold = KeyboardInputPrefs.compactOnVolumeHold(appContext),
            positionLocked = Prefs.isBubblePositionLocked(appContext),
            pause = Prefs.getPauseLength(appContext),
            microphoneMode = MicrophonePrefs.mode(appContext),
            pauseMediaForDictation = MicrophonePrefs.pauseMedia(appContext),
            accessSummary = settingsAccessSummary(account),
            signedIn = account.signedIn,
            selfHosted = com.govorun.lite.stylization.ManualTextStyles.usesOwnServer(appContext),
            voiceMarkerMode = VoiceMarkerPrefs.read(appContext),
            legacyVoiceMarker = VoiceMarkerPrefs.deliveryMarker(appContext) == "legacy_text",
            hideInSearch = Prefs.isHideInSearchEnabled(appContext),
            birdSelectionEdit = Prefs.showsBirdSelectionEdit(appContext),
            appFilterSummary = appFilterSummary(),
            keepScreenOn = Prefs.isKeepScreenOnEnabled(appContext),
            copyBirdDictationOnFailure = BirdClipboardPreferences.isEnabled(appContext),
            birdClipboardMode = BirdClipboardPreferences.mode(appContext),
            rememberLastDictation = com.govorun.lite.service.LastDictation.isEnabled(appContext),
            noNetworkInRoaming = network?.noNetworkInRoaming ?: true,
            offline = network?.offline == true,
            additionalFeaturesEnabled = AdditionalFeaturesPrefs.enabled(appContext),
            dictionaryRegexEnabled = DictionaryRegexPrefs.read(appContext),
            modelUnloadMinutes = ModelUnloadPrefs.read(appContext),
            autoStopMinutes = Prefs.getAutoStopMinutes(appContext),
            serviceEnabled = birdServiceEnabled,
            serviceConnected = serviceConnected,
            needsSurfaceChoice = needsChoice,
            dictationSurface = dictationSurface,
            keyboardSelected = keyboard == KeyboardSelection.GOVORUN,
            fullKeyboardInSearch = KeyboardInputPrefs.fullKeyboardInSearch(appContext),
            diagnosticEvents = localDiagnosticRows(appContext),
            birdConnectionNeedsAttention = !needsChoice && dictationSurface == com.govorun.lite.util.DictationSurface.BIRD &&
                birdConnectionNeedsAttention(birdServiceEnabled, serviceConnected),
        )
    }

    private fun appFilterSummary(): String {
        val mode = Prefs.getAppFilterMode(appContext)
        val count = Prefs.getAppFilterPackages(appContext).size
        return when {
            count == 0 -> appContext.getString(R.string.settings_app_filter_body_all)
            mode == Prefs.APP_FILTER_WHITELIST ->
                appContext.getString(R.string.settings_app_filter_body_whitelist, count)
            else -> appContext.getString(R.string.settings_app_filter_body_blacklist, count)
        }
    }
}
