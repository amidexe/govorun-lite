package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardLayout
import ru.govorun.keyboard.KeyboardService

internal fun SharedPreferences.savedKeyboardLayout() =
    KeyboardLayout.saved(getString(KeyboardLayout.PREFERENCE, null))

internal class KeyboardLanguages(private val service: InputMethodService) {
    private val manager = service.getSystemService(InputMethodManager::class.java)
    private val prefs = Appearance.prefs(service)
    private val method get() = manager.enabledGovorunKeyboard(service.packageName)
    private var initialized = false

    fun initialLanguage(layout: KeyboardLayout): KeyboardLayout {
        val ime = method ?: return layout
        val firstInput = !initialized
        val fresh = firstInput && !prefs.contains(KeyboardLayout.PREFERENCE)
        initialized = true
        val repaired = manager.restoreGovorunLanguages(ime)
        if (fresh || repaired) {
            val preferred = if (fresh) KeyboardLayout.RUSSIAN else layout
            if (fresh) prefs.edit().putString(KeyboardLayout.PREFERENCE, preferred.tag).apply()
            select(preferred)
            return preferred
        }
        return if (firstInput) systemLanguage(manager.currentInputMethodSubtype) ?: layout else layout
    }

    fun systemLanguage(subtype: InputMethodSubtype?): KeyboardLayout? {
        if (!initialized) return null
        val ime = method ?: return null
        // A single implicit Android subtype must not undo the user's in-keyboard choice.
        if (manager.getEnabledInputMethodSubtypeList(ime, true).size < 2) return null
        return layoutOf(subtype)
    }

    fun select(layout: KeyboardLayout) {
        val ime = method ?: return
        val enabled = manager.getEnabledInputMethodSubtypeList(ime, true)
        if (enabled.size < 2) return
        val target = enabled.firstOrNull { layoutOf(it) == layout } ?: return
        if (manager.currentInputMethodSubtype != target) service.switchInputMethod(ime.id, target)
    }

    @Suppress("DEPRECATION")
    private fun layoutOf(subtype: InputMethodSubtype?): KeyboardLayout? =
        KeyboardLayout.fromTag(subtype?.let { it.languageTag.ifEmpty { it.locale } })
}

internal fun InputMethodManager.enabledGovorunKeyboard(packageName: String): InputMethodInfo? =
    enabledInputMethodList.firstOrNull {
        it.packageName == packageName && it.serviceName == KeyboardService::class.java.name
    }

private fun InputMethodManager.restoreGovorunLanguages(method: InputMethodInfo): Boolean {
    if (Build.VERSION.SDK_INT < 34) return false
    val enabled = getEnabledInputMethodSubtypeList(method, false)
    val subtypes = (0 until method.subtypeCount).map(method::getSubtypeAt)
    if (enabled.containsAll(subtypes)) return false
    setExplicitlyEnabledInputMethodSubtypes(method.id, subtypes.map { it.hashCode() }.toIntArray())
    return getEnabledInputMethodSubtypeList(method, false).containsAll(subtypes)
}

internal const val EMOJI_KEY_IN_LETTERS = "emoji_key_in_letters"
