package com.govorun.lite.ui.onboarding

/** Available onboarding steps. Persistence stores names; each build selects its own order. */
enum class OnboardingStep {
    WELCOME,
    TRY_IT,
    DICTATION_SURFACE,
    ACCESSIBILITY,
    BATTERY,
    RECORDING_MODE,
}

internal fun parseOnboardingStep(value: String?): OnboardingStep = when (value) {
    "ONLINE_BETA", "ONLINE_STYLIZATION" -> OnboardingStep.DICTATION_SURFACE
    else -> when (val step = OnboardingStep.valueOf(value.orEmpty())) {
        OnboardingStep.WELCOME, OnboardingStep.TRY_IT -> step
        else -> OnboardingStep.DICTATION_SURFACE
    }
}
