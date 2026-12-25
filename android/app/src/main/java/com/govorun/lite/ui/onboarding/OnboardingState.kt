package com.govorun.lite.ui.onboarding

import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.RecordingModePrefs

data class OnboardingState(
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val micGranted: Boolean = false,
    val microphoneDeferred: Boolean = false,
    val micDeclined: Boolean = false,
    val micDenied: Boolean = false,
    val modelReady: Boolean = false,
    val recording: Boolean = false,
    val transcript: String = "",
    val accessibilityReady: Boolean = false,
    val batteryReady: Boolean = false,
    val switchSurface: Boolean = false,
    val keyboardInvitation: Boolean = false,
    val includeMicrophone: Boolean = true,
    val repairing: Boolean = false,
    val replay: Boolean = false,
    val repairInput: Boolean = false,
    val birdServiceEnabled: Boolean = false,
    val birdShortcutEnabled: Boolean = false,
    val keyboardOnlySetup: Boolean = false,
    val surface: DictationSurface? = null,
    val activeSurface: DictationSurface? = null,
    val unfinishedSurfaceSetup: Boolean = false,
    val keyboardEnabled: Boolean = false,
    val keyboardSelected: Boolean = false,
    val otherKeyboardSelected: Boolean = false,
    val otherKeyboardEnabled: Boolean = false,
    val recordingMode: String = RecordingModePrefs.REPEAT_TAP,
) {
    // A refusal only enables the existing Next action. It never advances setup by itself.
    val canDeferMicrophone get() = step == OnboardingStep.TRY_IT && !micGranted &&
        (micDeclined || micDenied || microphoneDeferred) && !repairing && !replay &&
        (!switchSurface || keyboardInvitation)
    val deferredKeyboard get() = microphoneDeferred && !micGranted && !repairing &&
        surface == DictationSurface.KEYBOARD
    val permissionOnly: Boolean get() = switchSurface || repairing
    val directSetup: Boolean get() = keyboardOnlySetup || repairing && activeSurface == DictationSurface.KEYBOARD

    val steps: List<OnboardingStep>
        get() = buildList {
            if (!switchSurface && !repairing) add(OnboardingStep.WELCOME)
            if (includeMicrophone && !keyboardInvitation) add(OnboardingStep.TRY_IT)
            if (!repairing || repairInput) add(OnboardingStep.DICTATION_SURFACE)
            if (includeMicrophone && keyboardInvitation) add(OnboardingStep.TRY_IT)
        }

    val canContinue: Boolean
        get() = when (step) {
            OnboardingStep.WELCOME -> true
            OnboardingStep.TRY_IT -> micGranted || canDeferMicrophone
            OnboardingStep.DICTATION_SURFACE -> when (surface) {
                DictationSurface.BIRD -> accessibilityReady && otherKeyboardSelected
                DictationSurface.KEYBOARD -> keyboardEnabled && keyboardSelected
                null -> false
            }
            OnboardingStep.ACCESSIBILITY -> accessibilityReady
            OnboardingStep.BATTERY -> true
            OnboardingStep.RECORDING_MODE -> true
        }

    val showMicrophoneTapCue: Boolean
        get() = step == OnboardingStep.TRY_IT &&
            modelReady &&
            !recording &&
            transcript.isBlank()
}

internal enum class SurfaceSetup(val title: String, val detail: String? = null) {
    ACCESSIBILITY(
        "Включить плавающую кнопку",
        "В спецвозможностях Android включите «Говорун — голосовой ввод».",
    ),
    RECONNECT_BIRD("Переподключите птичку", "В спецвозможностях Android выключите и снова включите «Говорун — голосовой ввод»."),
    DISABLE_SHORTCUT("Отключите системную кнопку", "В спецвозможностях Android отключите быстрый вызов Говоруна. Саму службу оставьте включённой."),
    ENABLE_OTHER("Включить другую клавиатуру", "Включите другую клавиатуру в настройках Android, затем выберите её для ввода."),
    PICK_OTHER("Выбрать другую клавиатуру", "Выберите в списке Android клавиатуру, рядом с которой будет появляться кнопка диктовки."),
    ENABLE_GOVORUN("Включить клавиатуру", "В настройках Android включите «Клавиатура Говоруна» и вернитесь в приложение."),
    PICK_GOVORUN("Выбрать клавиатуру", "В системном списке выберите «Клавиатура Говоруна».");

    val actionLabel: String get() = when (this) {
        PICK_OTHER, PICK_GOVORUN -> "Выбрать"
        RECONNECT_BIRD, DISABLE_SHORTCUT -> "Открыть настройки"
        else -> "Включить"
    }
}

internal val OnboardingState.nextSurfaceSetup: SurfaceSetup?
    get() = when (surface) {
        DictationSurface.BIRD -> when {
            birdShortcutEnabled -> SurfaceSetup.DISABLE_SHORTCUT
            birdServiceEnabled && !accessibilityReady -> SurfaceSetup.RECONNECT_BIRD
            !accessibilityReady -> SurfaceSetup.ACCESSIBILITY
            otherKeyboardSelected -> null
            !otherKeyboardEnabled -> SurfaceSetup.ENABLE_OTHER
            else -> SurfaceSetup.PICK_OTHER
        }
        DictationSurface.KEYBOARD -> when {
            !keyboardEnabled -> SurfaceSetup.ENABLE_GOVORUN
            !keyboardSelected -> SurfaceSetup.PICK_GOVORUN
            else -> null
        }
        null -> null
    }

internal object OnboardingSavedState {
    const val MIC = "setup_microphone_step"
    const val MIC_DECLINED = "setup_microphone_declined"
    const val REPAIR_INPUT = "repair_input_step"
    const val SURFACE = "dictation_surface"
    const val PENDING_SETUP = "surface_pending_setup"
    const val RETURNED_SETUP = "surface_returned_setup"
    const val WAITING_FOR_PICKER = "surface_waiting_for_picker"
    const val SETUP_LOST_FOCUS = "surface_setup_lost_focus"
    const val REPLAY_INITIAL_SURFACE = "replay_initial_surface"
    const val RECORDING_MODE = "onboarding_recording_mode"
}
