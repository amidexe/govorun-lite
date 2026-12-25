package com.govorun.lite.ui.settings

import com.govorun.lite.model.settings.BirdClipboardMode
import com.govorun.lite.model.settings.SettingsChange
import com.govorun.lite.model.settings.MicrophoneMode
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.UiAppearance
import com.govorun.lite.util.RecordingModePrefs
import com.govorun.lite.model.settings.UiThemeMode
import com.govorun.lite.model.settings.VoiceMarkerMode

data class SettingsUiState(
    val microphoneMode: MicrophoneMode = MicrophoneMode.HEADSET,
    val pauseMediaForDictation: Boolean = true,
    val themeMode: UiThemeMode,
    val dynamicColor: Boolean,
    val bubbleSide: String,
    val bubbleSize: Float,
    val bubbleAlpha: Float,
    val edgeMargin: Int,
    val recordingMode: String,
    val haptics: Boolean,
    val volumeKey: Boolean = false,
    val compactOnVolumeHold: Boolean = false,
    val positionLocked: Boolean,
    val pause: String,
    val accessSummary: String,
    val voiceMarkerMode: VoiceMarkerMode,
    val hideInSearch: Boolean,
    val appFilterSummary: String,
    val keepScreenOn: Boolean,
    val autoStopMinutes: Int,
    val serviceEnabled: Boolean,
    val serviceConnected: Boolean = serviceEnabled,
    val needsSurfaceChoice: Boolean = false,
    val dictationSurface: DictationSurface? = null,
    val keyboardSelected: Boolean = false,
    val fullKeyboardInSearch: Boolean = false,
    val diagnosticEvents: List<DiagnosticEventRow> = emptyList(),
    val birdConnectionNeedsAttention: Boolean = false,
    val edgeMarginCustomized: Boolean = false,
    val recordingAlpha: Float = Prefs.BUBBLE_RECORDING_ALPHA_DEFAULT,
    val birdColor: String = com.govorun.lite.overlay.BirdColors.DEFAULT,
    val edgeMarginMax: Int = Prefs.BUBBLE_EDGE_MARGIN_MAX,
    val legacyVoiceMarker: Boolean = false,
    val modelUnloadMinutes: Int = 0,
    val copyBirdDictationOnFailure: Boolean = false,
    val rememberLastDictation: Boolean = true,
    val noNetworkInRoaming: Boolean = true,
    val offline: Boolean = false,
    val additionalFeaturesEnabled: Boolean = false,
    val dictionaryRegexEnabled: Boolean = false,
    val signedIn: Boolean = false,
    val selfHosted: Boolean = false,
    val birdSelectionEdit: Boolean = false,
    /** The documents base did not open: settings read as defaults and are not kept. */
    val storageUnavailable: Boolean = false,
    val legacyBirdOptIn: Boolean? = null,
    val volumeDoublePress: Boolean = false,
    val birdClipboardMode: BirdClipboardMode = BirdClipboardMode.INSERT,
) {
    internal val volumeKeyUnavailable get() = volumeKey && !(serviceEnabled && serviceConnected)

    companion object {
        fun loading() = SettingsUiState(
            themeMode = UiThemeMode.SYSTEM,
            dynamicColor = UiAppearance().dynamicColor,
            bubbleSide = Prefs.BUBBLE_SIDE_RIGHT,
            bubbleSize = Prefs.BUBBLE_SIZE_DEFAULT,
            bubbleAlpha = Prefs.BUBBLE_ALPHA_DEFAULT,
            edgeMargin = Prefs.BUBBLE_EDGE_MARGIN_DEFAULT,
            recordingMode = RecordingModePrefs.defaultMode(),
            haptics = false,
            positionLocked = false,
            pause = Prefs.PAUSE_DEFAULT,
            accessSummary = "",
            voiceMarkerMode = VoiceMarkerMode.OFF,
            hideInSearch = false,
            appFilterSummary = "",
            keepScreenOn = false,
            autoStopMinutes = Prefs.AUTO_STOP_DEFAULT,
            serviceEnabled = false,
        )
    }
}

data class DiagnosticEventRow(
    val day: String,
    val time: String,
    val title: String,
    val detail: String? = null,
    val attention: Boolean = false,
    val category: String = "Приложение",
    val success: Boolean = false,
    val expandable: Boolean = false,
    val compact: String? = null,
)

sealed interface SettingsEvent {
    data object Back : SettingsEvent
    data class Change(val value: SettingsChange) : SettingsEvent
    data class SetCompactOnVolumeHold(val enabled: Boolean) : SettingsEvent
    data class SetFullKeyboardInSearch(val enabled: Boolean) : SettingsEvent
    data class SetOffline(val enabled: Boolean) : SettingsEvent
    data class SetAdditionalFeatures(val enabled: Boolean) : SettingsEvent
    data class SetDictionaryRegex(val enabled: Boolean) : SettingsEvent
    data object OpenStylization : SettingsEvent
    data object OpenAccount : SettingsEvent
    data object OpenSubscription : SettingsEvent
    data object OpenDictionary : SettingsEvent
    data object OpenAppFilter : SettingsEvent
    data object OpenBenchmark : SettingsEvent
    data object OpenReview : SettingsEvent
    data object OpenProducts : SettingsEvent
    data object OpenAuthorizedApps : SettingsEvent
    data object OpenAccessibility : SettingsEvent
    data object OpenDictationSurface : SettingsEvent
    data object OpenKeyboardSettings : SettingsEvent
    data object OpenPrivacy : SettingsEvent
    data object OpenLicenses : SettingsEvent
    data object OpenDesktopVersions : SettingsEvent
    data object OpenSource : SettingsEvent
    data object ReplayOnboarding : SettingsEvent
    data object RequestVolumeKeyAccess : SettingsEvent
    data object OpenJournal : SettingsEvent
    data object ClearDiagnostics : SettingsEvent
    data object CopyDiagnostics : SettingsEvent
    data object ResetAppearance : SettingsEvent

    val updatesSnapshot: Boolean
        get() = this !is Back &&
            this !is OpenStylization &&
            this !is OpenAccount &&
            this !is OpenSubscription &&
            this !is OpenDictionary &&
            this !is OpenAppFilter &&
            this !is OpenBenchmark &&
            this !is OpenReview && this !is OpenProducts &&
            this !is OpenAuthorizedApps &&
            this !is OpenAccessibility &&
            this !is OpenDictationSurface &&
            this !is OpenKeyboardSettings &&
            this !is OpenJournal &&
            this !is OpenPrivacy &&
            this !is OpenLicenses &&
            this !is OpenSource && this !is OpenDesktopVersions &&
            this !is ReplayOnboarding &&
            this !is RequestVolumeKeyAccess &&
            this !is CopyDiagnostics
}
