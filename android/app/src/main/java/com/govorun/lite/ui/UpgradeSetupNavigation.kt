package com.govorun.lite.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.ui.home.HomeEvent
import com.govorun.lite.ui.settings.SettingsPage
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.util.StorageKeys

/** Resume the requested settings after the one-time upgrade setup, including after recreation. */
internal class UpgradeSetupNavigation(private val activity: MainActivity, resume: (HomeEvent) -> Unit) {
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val destination = result.data?.getStringExtra(DESTINATION)
            if (destination == INPUT_SETTINGS) {
                resume(if (DictationSurfaceSettings.current(activity) == DictationSurface.KEYBOARD) HomeEvent.OpenKeyboard else HomeEvent.OpenBird)
            } else SettingsPage.entries.firstOrNull { it.name == destination }?.let { resume(HomeEvent.OpenSection(it)) }
        }
    }

    fun openBeforeSettings(event: HomeEvent): Boolean {
        val destination = when (event) {
            is HomeEvent.OpenSection -> event.page.name
            HomeEvent.OpenKeyboard, HomeEvent.OpenBird -> INPUT_SETTINGS
            else -> return false
        }
        if (!HomePreferences.keyboardIntroVisible(activity)) return false
        launcher.launch(OnboardingActivity.dictationSurfaceIntent(activity, tryKeyboard = true).putExtra(DESTINATION, destination))
        return true
    }

    fun openInitialSetupIfNeeded(): Boolean {
        val prefs = GovorunPreferences.of(activity, StorageKeys.PREFS_FILE)
        if (prefs.getBoolean(StorageKeys.Key.ONBOARDING_DONE, false)) return false
        activity.startActivity(Intent(activity, OnboardingActivity::class.java).setAction(MainActivity.ACTION_KEYBOARD_HOME))
        activity.finish()
        return true
    }

    companion object {
        private const val DESTINATION = "upgrade_settings_destination"
        private const val INPUT_SETTINGS = "current_input"
        fun completion(request: Intent) = Intent().putExtra(DESTINATION, request.getStringExtra(DESTINATION))
    }
}
