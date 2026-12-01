package com.govorun.lite.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.govorun.lite.storage.GovorunPreferences

enum class DictationSurface(val title: String) {
    BIRD("Птичка"),
    KEYBOARD("Клавиатура Говоруна"),
}

internal object DictationSurfaceSettings {
    enum class KeyboardSelection { GOVORUN, OTHER, NONE }

    internal const val SURFACE_CONFIRMED = "dictation_surface_confirmed"
    internal const val KEYBOARD_INTRO = "keyboard_intro_on_upgrade"
    private const val IME_CLASS = "ru.govorun.keyboard.KeyboardService"
    private const val EXCLUSIVE_MODE_MIGRATED = "exclusive_dictation_mode_migrated"
    private const val SETTINGS_CLASS = "ru.govorun.keyboard.SetupActivity"

    val keyboardSelectionUri get() = Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD)

    fun observeKeyboardSetup(context: Context, observer: ContentObserver) {
        context.contentResolver.registerContentObserver(keyboardSelectionUri, false, observer)
        context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, observer)
    }

    // The selected Govorun IME already provides dictation. Keep the saved choice
    // for when Android switches away, including after a temporary IME switch.
    fun current(context: Context, selection: KeyboardSelection = keyboardSelection(context)): DictationSurface =
        if (selection == KeyboardSelection.GOVORUN) DictationSurface.KEYBOARD else preferred(context)

    fun preferred(context: Context): DictationSurface =
        if (prefs(context).getBoolean(StorageKeys.Key.DICTATION_IN_KEYBOARD, false))
            DictationSurface.KEYBOARD else DictationSurface.BIRD

    fun canShowFloatingBird(context: Context): Boolean =
        keyboardSelection(context) == KeyboardSelection.OTHER && preferred(context) == DictationSurface.BIRD &&
            birdAllowed(context)

    private fun birdAllowed(context: Context): Boolean = with(prefs(context)) {
        getBoolean(SURFACE_CONFIRMED, false) || getBoolean(StorageKeys.Key.FLOATING_BIRD_ENABLED, true)
    }

    fun migrateExclusiveMode(context: Context) {
        val settings = prefs(context)
        if (settings.getBoolean(EXCLUSIVE_MODE_MIGRATED, false)) return
        val keyboard = current(context) == DictationSurface.KEYBOARD
        settings.edit().putBoolean(StorageKeys.Key.DICTATION_IN_KEYBOARD, keyboard)
            .putBoolean(KEYBOARD_INTRO, !keyboard && settings.getBoolean(StorageKeys.Key.ONBOARDING_DONE, false))
            .putBoolean(EXCLUSIVE_MODE_MIGRATED, true).apply()
    }

    fun select(context: Context, surface: DictationSurface) {
        prefs(context).edit()
            .putBoolean(SURFACE_CONFIRMED, true)
            .putBoolean(StorageKeys.Key.DICTATION_IN_KEYBOARD, surface == DictationSurface.KEYBOARD)
            .apply()
    }

    // Migration used BIRD as the fallback even when the user never selected it.
    fun needsChoice(context: Context, surface: DictationSurface, birdServiceEnabled: Boolean): Boolean =
        surface == DictationSurface.BIRD && !prefs(context).getBoolean(SURFACE_CONFIRMED, false) &&
            (!birdServiceEnabled || !birdAllowed(context))

    fun keyboardEnabled(context: Context): Boolean = enabledKeyboard(context) != null

    fun keyboardSettingsIntent(context: Context): Intent? =
        Intent().setClassName(context.packageName, SETTINGS_CLASS)

    fun enableKeyboardIntent(context: Context, forGovorun: Boolean = true): Intent {
        val settings = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
        return if (forGovorun) settings.highlightSettingsRow(ComponentName(context.packageName, IME_CLASS).flattenToShortString())
            else settings
    }

    private fun enabledKeyboard(context: Context) = enabledKeyboards(context)
        .firstOrNull { ComponentName.unflattenFromString(it.id) == ComponentName(context.packageName, IME_CLASS) }

    fun otherKeyboardEnabled(context: Context): Boolean =
        enabledKeyboards(context).any { ComponentName.unflattenFromString(it.id) != ComponentName(context.packageName, IME_CLASS) }

    fun keyboardSelection(context: Context): KeyboardSelection {
        val selected = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.let(ComponentName::unflattenFromString)
        return when (selected) {
            null -> KeyboardSelection.NONE
            ComponentName(context.packageName, IME_CLASS) -> KeyboardSelection.GOVORUN
            else -> KeyboardSelection.OTHER
        }
    }

    private fun enabledKeyboards(context: Context) =
        context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList.orEmpty()

    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
