package com.govorun.lite.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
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
    internal const val LEGACY_BIRD_ALLOWED = "floating_bird_android_12"
    private const val SETTINGS_CLASS = "ru.govorun.keyboard.SetupActivity"

    val keyboardSelectionUri get() = Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD)

    fun observeKeyboardSetup(context: Context, observer: ContentObserver) {
        context.contentResolver.registerContentObserver(keyboardSelectionUri, false, observer)
        context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, observer)
    }

    // The selected Govorun IME already provides dictation. Keep the saved choice
    // for when Android switches away, including after a temporary IME switch.
    fun current(context: Context, selection: KeyboardSelection = keyboardSelection(context)): DictationSurface =
        if (selection == KeyboardSelection.GOVORUN || !supportsFloatingBird(context))
            DictationSurface.KEYBOARD else preferred(context)

    fun legacyBirdOptIn(context: Context): Boolean? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) null
        else prefs(context).getBoolean(LEGACY_BIRD_ALLOWED, false)

    fun supportsFloatingBird(context: Context): Boolean = legacyBirdOptIn(context) != false

    fun setLegacyBirdOptIn(context: Context, enabled: Boolean) {
        val previous = legacyBirdOptIn(context) ?: return
        if (enabled == previous) return
        prefs(context).edit().apply {
            putBoolean(LEGACY_BIRD_ALLOWED, enabled)
            // Unlocking restores the option. Selecting it still goes through input setup.
            if (enabled) putBoolean(StorageKeys.Key.DICTATION_IN_KEYBOARD, true)
        }.apply()
    }

    fun preferred(context: Context): DictationSurface =
        if (prefs(context).getBoolean(StorageKeys.Key.DICTATION_IN_KEYBOARD, false))
            DictationSurface.KEYBOARD else DictationSurface.BIRD

    fun canShowFloatingBird(context: Context): Boolean =
        supportsFloatingBird(context) && keyboardSelection(context) == KeyboardSelection.OTHER &&
            preferred(context) == DictationSurface.BIRD && birdAllowed(context)

    private fun birdAllowed(context: Context): Boolean = with(prefs(context)) {
        getBoolean(SURFACE_CONFIRMED, false) || getBoolean(StorageKeys.Key.FLOATING_BIRD_ENABLED, true)
    }

    fun migrateExclusiveMode(context: Context) {
        val settings = prefs(context)
        val exclusiveModeMigrated = settings.getBoolean(EXCLUSIVE_MODE_MIGRATED, false)
        val needsLegacyBirdMigration = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            !settings.contains(LEGACY_BIRD_ALLOWED)
        if (exclusiveModeMigrated && !needsLegacyBirdMigration) return

        val onboarded = settings.getBoolean(StorageKeys.Key.ONBOARDING_DONE, false)
        val savedSurface = preferred(context)
        // Earlier releases used BIRD even as an unconfirmed default.
        val keepExistingBird = needsLegacyBirdMigration && onboarded && savedSurface == DictationSurface.BIRD &&
            (settings.getBoolean(SURFACE_CONFIRMED, false) ||
                (birdAllowed(context) && AccessibilityHelper.isLiteServiceEnabled(context)))
        settings.edit().apply {
            if (needsLegacyBirdMigration) putBoolean(LEGACY_BIRD_ALLOWED, keepExistingBird)
            if (!exclusiveModeMigrated) {
                val keyboard = savedSurface == DictationSurface.KEYBOARD ||
                    (!keepExistingBird && keyboardSelection(context) == KeyboardSelection.GOVORUN)
                putBoolean(StorageKeys.Key.DICTATION_IN_KEYBOARD, keyboard)
                putBoolean(KEYBOARD_INTRO, !keyboard && onboarded)
                putBoolean(EXCLUSIVE_MODE_MIGRATED, true)
            }
            if (keepExistingBird) remove(KEYBOARD_INTRO)
        }.apply()
    }

    fun select(context: Context, surface: DictationSurface) {
        if (surface == DictationSurface.BIRD && !supportsFloatingBird(context)) return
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
