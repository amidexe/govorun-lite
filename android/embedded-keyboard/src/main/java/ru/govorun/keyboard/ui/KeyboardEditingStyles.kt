// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import ru.govorun.keyboard.KeyboardEditStyle

internal object KeyboardEditingStyles {
    private const val ORDER = "keyboard_edit_style_order"
    private const val SHORTCUT = "keyboard_edit_style_shortcut."
    private const val SHORTCUT_ICON = "keyboard_edit_style_shortcut.icon."
    private const val SHORTCUT_TONE = "keyboard_edit_style_shortcut.tone."

    fun isPreference(key: String?) = key == ORDER || key?.startsWith(SHORTCUT) == true

    fun isPinned(prefs: SharedPreferences, id: String) = prefs.getBoolean(SHORTCUT + id, false)

    fun shortcuts(prefs: SharedPreferences, catalog: List<KeyboardEditStyle>): List<KeyboardStyleShortcut> =
        ordered(prefs, catalog).filter { isPinned(prefs, it.id) }.map { style ->
            val icon = prefs.getString(SHORTCUT_ICON + style.id, null)
            val tone = prefs.getString(SHORTCUT_TONE + style.id, null)
            KeyboardStyleShortcut(style,
                ShortcutIcon.entries.firstOrNull { it.name == icon } ?: ShortcutIcon.SPARKLES,
                ShortcutTone.entries.firstOrNull { it.name == tone } ?: ShortcutTone.THEME)
        }

    fun saveShortcut(editor: SharedPreferences.Editor, shortcut: KeyboardStyleShortcut) {
        val id = shortcut.style.id
        editor.putBoolean(SHORTCUT + id, true)
            .putString(SHORTCUT_ICON + id, shortcut.icon.name)
            .putString(SHORTCUT_TONE + id, shortcut.tone.name)
    }

    fun removeShortcut(editor: SharedPreferences.Editor, shortcut: KeyboardStyleShortcut) {
        val id = shortcut.style.id
        editor.remove(SHORTCUT + id).remove(SHORTCUT_ICON + id).remove(SHORTCUT_TONE + id)
    }

    fun isShortcutPreference(key: String, selfHosted: Boolean): Boolean {
        val id = key.removePrefix(SHORTCUT).removePrefix("icon.").removePrefix("tone.")
        return key.startsWith(SHORTCUT) && id.startsWith("own:") == selfHosted
    }

    fun resetShortcuts(prefs: SharedPreferences, editor: SharedPreferences.Editor, selfHosted: Boolean) {
        prefs.all.keys.filter { isShortcutPreference(it, selfHosted) }.forEach(editor::remove)
    }

    private fun savedOrder(prefs: SharedPreferences) =
        prefs.getString(ORDER, null).orEmpty().split(',').filter(String::isNotEmpty).distinct()

    private fun ordered(prefs: SharedPreferences, catalog: List<KeyboardEditStyle>): List<KeyboardEditStyle> {
        val byId = catalog.associateBy(KeyboardEditStyle::id)
        return (savedOrder(prefs).mapNotNull(byId::get) + catalog).distinctBy(KeyboardEditStyle::id)
    }
}
