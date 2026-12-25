package com.govorun.lite.util

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences

/** Device-local choices that only affect the Android home screen. */
object HomePreferences {
    private const val FILE_NAME = StorageKeys.PREFS_FILE
    private const val KEY_SHOW_DICTIONARY_ON_HOME = "show_dictionary_on_home"
    private const val KEY_STARTER_GUIDANCE_DISMISSED = "starter_guidance_dismissed"
    private const val KEY_MICROPHONE_SETTINGS_REQUIRED = "microphone_settings_required"

    const val DEFAULT_SHOW_DICTIONARY_ON_HOME = false

    fun showDictionaryOnHome(context: Context): Boolean =
        GovorunPreferences.of(context, FILE_NAME)
            .getBoolean(
                KEY_SHOW_DICTIONARY_ON_HOME,
                DEFAULT_SHOW_DICTIONARY_ON_HOME,
            )

    fun setShowDictionaryOnHome(context: Context, visible: Boolean) {
        GovorunPreferences.of(context, FILE_NAME)
            .edit()
            .putBoolean(KEY_SHOW_DICTIONARY_ON_HOME, visible)
            .apply()
    }

    fun starterGuidanceDismissed(context: Context): Boolean =
        GovorunPreferences.of(context, FILE_NAME)
            .getBoolean(KEY_STARTER_GUIDANCE_DISMISSED, false)

    fun dismissStarterGuidance(context: Context) {
        GovorunPreferences.of(context, FILE_NAME)
            .edit().putBoolean(KEY_STARTER_GUIDANCE_DISMISSED, true).apply()
    }

    fun resetStarterGuidance(context: Context) {
        GovorunPreferences.of(context, FILE_NAME)
            .edit().remove(KEY_STARTER_GUIDANCE_DISMISSED).apply()
    }

    fun keyboardIntroVisible(context: Context) = GovorunPreferences.of(context, FILE_NAME)
        .getBoolean(DictationSurfaceSettings.KEYBOARD_INTRO, false)

    // Older versions also saved the default «Готово» as a dismissal.
    private const val KEY_IMPROVEMENT_DECLINED = "improvement_invitation_declined"
    private const val KEY_IMPROVEMENT_USES = "improvement_intro_uses"
    private const val IMPROVEMENT_INTRO_USES = 3

    fun dismissImprovementInvitation(context: Context) {
        GovorunPreferences.of(context, FILE_NAME).edit().putBoolean(KEY_IMPROVEMENT_DECLINED, true).apply()
    }

    fun improvementIntroductionPending(context: Context): Boolean = with(GovorunPreferences.of(context, FILE_NAME)) {
        !getBoolean(KEY_IMPROVEMENT_DECLINED, false) && getInt(KEY_IMPROVEMENT_USES, 0) < IMPROVEMENT_INTRO_USES
    }

    @Synchronized fun recordImprovementUse(context: Context) {
        val prefs = GovorunPreferences.of(context, FILE_NAME)
        val uses = prefs.getInt(KEY_IMPROVEMENT_USES, 0)
        if (uses < IMPROVEMENT_INTRO_USES) prefs.edit().putInt(KEY_IMPROVEMENT_USES, uses + 1).apply()
    }

    fun dismissKeyboardIntro(context: Context) {
        GovorunPreferences.of(context, FILE_NAME).edit().remove(DictationSurfaceSettings.KEYBOARD_INTRO).apply()
    }

    fun reviewInviteSeen(context: Context) = GovorunPreferences.of(context, FILE_NAME)
        .getBoolean("statistics_review_seen", false)

    fun markReviewInviteSeen(context: Context) {
        GovorunPreferences.of(context, FILE_NAME).edit().putBoolean("statistics_review_seen", true).apply()
    }

    // This is an explicit choice in setup. A denied or revoked permission alone isn't a choice.
    fun microphoneDeferred(context: Context) = GovorunPreferences.of(context, FILE_NAME)
        .getBoolean("keyboard_microphone_deferred", false)

    fun deferMicrophone(context: Context, deferred: Boolean) {
        GovorunPreferences.of(context, FILE_NAME).edit()
            .putBoolean("keyboard_microphone_deferred", deferred).apply()
    }

    fun microphoneSettingsRequired(context: Context): Boolean = GovorunPreferences.of(context, FILE_NAME)
        .getBoolean(KEY_MICROPHONE_SETTINGS_REQUIRED, false)

    fun setMicrophoneSettingsRequired(context: Context, required: Boolean) {
        GovorunPreferences.of(context, FILE_NAME)
            .edit().putBoolean(KEY_MICROPHONE_SETTINGS_REQUIRED, required).apply()
    }
}
