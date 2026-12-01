package com.govorun.lite.stylization

import android.content.Context
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys

internal object AppDictationImprovement {
    private const val REVIEW = "dictation_rules_review_v2"
    private fun settings(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)

    fun migrate(context: Context) {
        if (GovorunPreferences.unavailable(context)) return
        val prefs = settings(context)
        if (prefs.contains(REVIEW)) return
        StylizationServerPreferences.migrateAutomaticChoice(context)
        StylizationStylePreferences.migrateLegacyAppRules(context)
        prefs.edit().putBoolean(REVIEW, StylizationStylePreferences.appProfiles(context).isNotEmpty()).apply()
    }

    fun needsReview(context: Context) = settings(context).getBoolean(REVIEW, false)
    fun reviewed(context: Context) = settings(context).edit().putBoolean(REVIEW, false).apply()
}
