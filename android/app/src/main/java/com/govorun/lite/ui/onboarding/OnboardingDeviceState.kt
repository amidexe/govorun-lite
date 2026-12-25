package com.govorun.lite.ui.onboarding

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.content.Context
import com.govorun.lite.util.AccessibilityHelper
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.DictationSurfaceSettings.KeyboardSelection

internal fun OnboardingState.readInputSetup(context: Context): OnboardingState {
    val keyboard = DictationSurfaceSettings.keyboardSelection(context)
    val keyboardOnly = deferredKeyboard || !DictationSurfaceSettings.supportsFloatingBird(context)
    return copy(
        keyboardOnlySetup = keyboardOnly,
        surface = if (keyboardOnly) DictationSurface.KEYBOARD else surface,
        activeSurface = DictationSurfaceSettings.current(context, keyboard),
        keyboardEnabled = DictationSurfaceSettings.keyboardEnabled(context),
        keyboardSelected = keyboard == KeyboardSelection.GOVORUN,
        otherKeyboardSelected = keyboard == KeyboardSelection.OTHER,
        otherKeyboardEnabled = DictationSurfaceSettings.otherKeyboardEnabled(context),
        birdServiceEnabled = AccessibilityHelper.isLiteServiceEnabled(context),
        birdShortcutEnabled = AccessibilityHelper.isLiteShortcutEnabled(context),
    )
}

internal fun Activity.requestBattery() {
    val action = if (isBatteryAllowed()) {
        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
    } else {
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
    }
    val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) {
        intent.data = Uri.parse("package:$packageName")
    }
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        startActivity(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

internal fun Context.isBatteryAllowed() =
    (getSystemService(Context.POWER_SERVICE) as? PowerManager)
        ?.isIgnoringBatteryOptimizations(packageName) == true
