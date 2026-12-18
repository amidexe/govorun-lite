package com.govorun.lite.model.settings

enum class BirdClipboardMode { INSERT, INSERT_AND_COPY, COPY_ONLY }

sealed interface SettingsChange {
    data class SetThemeMode(val value: UiThemeMode) : SettingsChange
    data class SetDynamicColor(val enabled: Boolean) : SettingsChange
    data class SetBubbleSide(val value: String) : SettingsChange
    data class SetBubbleSize(val value: Float) : SettingsChange
    data class SetBubbleAlpha(val value: Float) : SettingsChange
    data class SetBubbleRecordingAlpha(val value: Float) : SettingsChange
    data class SetBirdColor(val value: String) : SettingsChange
    data class SetEdgeMargin(val value: Int) : SettingsChange
    data class SetRecordingMode(val value: String) : SettingsChange
    data class SetHaptics(val enabled: Boolean) : SettingsChange
    data class SetVolumeKey(val enabled: Boolean) : SettingsChange
    data class SetVolumeDoublePress(val enabled: Boolean) : SettingsChange
    data class SetLegacyBirdOptIn(val enabled: Boolean) : SettingsChange
    data class SetButtonHoldPlain(val plain: Boolean) : SettingsChange
    data class SetVolumeHoldPlain(val plain: Boolean) : SettingsChange
    data class SetPositionLocked(val enabled: Boolean) : SettingsChange
    data class SetHeadsetMicrophone(val mode: MicrophoneMode) : SettingsChange {
        constructor(enabled: Boolean) : this(if (enabled) MicrophoneMode.HEADSET else MicrophoneMode.PHONE)
    }
    data class SetPauseMediaForDictation(val enabled: Boolean) : SettingsChange
    data class SetPause(val value: String) : SettingsChange
    data class SetVoiceMarkerMode(val mode: VoiceMarkerMode) : SettingsChange
    data class SetHideInSearch(val enabled: Boolean) : SettingsChange
    data class SetBirdSelectionEdit(val enabled: Boolean) : SettingsChange
    data class SetKeepScreenOn(val enabled: Boolean) : SettingsChange
    data class SetCopyBirdDictationOnFailure(val enabled: Boolean) : SettingsChange
    data class SetBirdClipboardMode(val mode: BirdClipboardMode) : SettingsChange
    data class SetRememberLastDictation(val enabled: Boolean) : SettingsChange
    data class SetModelUnloadMinutes(val minutes: Int) : SettingsChange
    data class SetAutoStop(val minutes: Int) : SettingsChange
    data class SetNoNetworkInRoaming(val enabled: Boolean) : SettingsChange
}
