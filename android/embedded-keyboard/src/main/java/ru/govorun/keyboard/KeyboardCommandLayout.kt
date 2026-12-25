// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.SharedPreferences
import ru.govorun.keyboard.ui.KeyboardEditingStyles
import ru.govorun.keyboard.ui.KeyboardStyleShortcut
import ru.govorun.keyboard.ui.KeyboardToolbarItem

internal enum class KeyboardCommandPosition { START, CENTER, END }

internal data class KeyboardCommandLayout(
    val order: List<String>,
    val hidden: Set<String>,
    val position: KeyboardCommandPosition = KeyboardCommandPosition.CENTER,
    val expanded: Boolean = false,
) {
    val columnLimit get() = if (expanded) 0 else DEFAULT_COMMAND_COLUMNS
    val commands get() = order.mapNotNull { key -> KeyboardCommand.entries.firstOrNull { it.name == key } }
    val visible get() = commands.filterNot { it.name in hidden }

    fun show(command: KeyboardCommand) =
        copy(order = (order - command.name) + command.name, hidden = hidden - command.name)
    fun hide(command: KeyboardCommand) = copy(hidden = hidden + command.name)

    fun items(shortcuts: List<KeyboardStyleShortcut>, selfHosted: Boolean = false): List<KeyboardToolbarItem> {
        val active = visible.map { KeyboardToolbarItem.Command(it, selfHosted) } + shortcuts.map { KeyboardToolbarItem.Style(it) }
        val byKey = active.associateBy(KeyboardToolbarItem::key)
        return (order.mapNotNull(byKey::get) + active).distinctBy(KeyboardToolbarItem::key)
    }

    fun move(active: List<KeyboardToolbarItem>, from: Int, to: Int): KeyboardCommandLayout {
        if (from !in active.indices || to !in active.indices || from == to) return this
        val reordered = active.map(KeyboardToolbarItem::key).toMutableList()
        reordered.add(to, reordered.removeAt(from))
        return copy(order = reordered + order.filterNot(reordered::contains))
    }

    fun add(shortcut: KeyboardStyleShortcut) = copy(order = (order - shortcut.key) + shortcut.key)
    fun remove(shortcut: KeyboardStyleShortcut) = copy(order = order - shortcut.key)

    fun write(editor: SharedPreferences.Editor, selfHosted: Boolean) =
        editor.putString(scoped(KeyboardCommand.ORDER, selfHosted), order.joinToString(","))
            .putStringSet(scoped(HIDDEN, selfHosted), hidden)
            .putString(scoped(POSITION, selfHosted), position.name)
            .putBoolean(scoped(EXPANDED, selfHosted), expanded)

    companion object {
        private const val POSITION = "keyboard_commands_position"
        private const val HIDDEN = "keyboard_commands_hidden"
        private const val EXPANDED = "keyboard_commands_expanded"
        private const val OWN_SUFFIX = "_self_hosted"
        private val keys = listOf(KeyboardCommand.ORDER, HIDDEN, POSITION, EXPANDED)
        private val commandNames = KeyboardCommand.entries.map(KeyboardCommand::name)
        private val hiddenByDefault = setOf(KeyboardCommand.DICTATION_DICTIONARY.name,
            KeyboardCommand.SELECT_ALL.name, KeyboardCommand.COPY.name, KeyboardCommand.PASTE.name,
            KeyboardCommand.CUT.name, KeyboardCommand.LEFT.name, KeyboardCommand.RIGHT.name)
        private fun scoped(key: String, selfHosted: Boolean) = if (selfHosted) key + OWN_SUFFIX else key
        fun isPreference(key: String?) = key in keys || key?.removeSuffix(OWN_SUFFIX) in keys
        fun defaults() = KeyboardCommandLayout(commandNames, hiddenByDefault)

        // The previous version saved both layouts together. Snapshot that layout
        // before either panel can be edited, keeping the original Govorun keys.
        @Synchronized
        fun splitLegacyLayout(prefs: SharedPreferences) {
            if (prefs.contains(scoped(KeyboardCommand.ORDER, true))) return
            val layout = read(prefs, selfHosted = true, sourceSelfHosted = false)
            val editor = prefs.edit()
            layout.write(editor, selfHosted = true).apply()
        }

        fun reset(editor: SharedPreferences.Editor, selfHosted: Boolean) {
            keys.forEach { editor.remove(scoped(it, selfHosted)) }
            if (selfHosted) editor.putString(scoped(KeyboardCommand.ORDER, true), "")
        }

        fun pastePinned(prefs: SharedPreferences, selfHosted: Boolean): Boolean {
            val name = KeyboardCommand.PASTE.name
            val order = prefs.getString(scoped(KeyboardCommand.ORDER, selfHosted), null) ?: return false
            if (name in prefs.getStringSet(scoped(HIDDEN, selfHosted), null).orEmpty()) return false
            // Check whole keys without splitting the saved order on every keystroke.
            var start = 0
            while (start < order.length) {
                val end = order.indexOf(',', start).let { if (it < 0) order.length else it }
                if (end - start == name.length && order.startsWith(name, start)) return true
                start = end + 1
            }
            return false
        }

        fun hasCommands(prefs: SharedPreferences, selfHosted: Boolean, canSplit: Boolean = false, hasEdits: () -> Boolean): Boolean {
            val hidden = readHidden(prefs, selfHosted, prefs.getString(scoped(KeyboardCommand.ORDER, selfHosted), null))
            return KeyboardCommand.entries.any { it != KeyboardCommand.IMPROVE && (it != KeyboardCommand.SPLIT || canSplit) && it.name !in hidden } ||
                KeyboardCommand.IMPROVE.name !in hidden && hasEdits()
        }

        fun read(prefs: SharedPreferences, selfHosted: Boolean, sourceSelfHosted: Boolean = selfHosted): KeyboardCommandLayout {
            val saved = prefs.getString(scoped(KeyboardCommand.ORDER, sourceSelfHosted), null)
            val keys = saved?.split(',').orEmpty().filter(String::isNotEmpty)
            val order = keys.mapNotNull { key ->
                when (key) {
                    "EDIT" -> KeyboardCommand.IMPROVE.name.takeUnless(keys::contains)
                    else -> key
                }
            }
            val position = prefs.getString(scoped(POSITION, sourceSelfHosted), null)
            val all = withSplit(order.filterNot {
                it.startsWith("style:") && it.startsWith("style:own:") != selfHosted
            })
            val hidden = readHidden(prefs, sourceSelfHosted, saved)
            val expandedKey = scoped(EXPANDED, sourceSelfHosted)
            // Preserve a previously customised long row. Once saved, the switch takes precedence over its length.
            val expanded = if (prefs.contains(expandedKey)) prefs.getBoolean(expandedKey, false)
            else !saved.isNullOrEmpty() && all.count { key ->
                key != KeyboardCommand.SPLIT.name && key !in hidden && (key in commandNames || key.startsWith("style:") &&
                    KeyboardEditingStyles.isPinned(prefs, key.removePrefix("style:")))
            } > DEFAULT_COMMAND_COLUMNS
            return KeyboardCommandLayout(
                all, hidden,
                KeyboardCommandPosition.entries.firstOrNull { it.name == position } ?: KeyboardCommandPosition.CENTER,
                expanded,
            )
        }

        // The default row offers Split near the start. In a saved custom row
        // the command stays available to add, without changing visible tools.
        internal fun withSplit(order: List<String>): List<String> {
            if (order.isEmpty()) return commandNames
            val split = KeyboardCommand.SPLIT.name
            val keys = order.toMutableList()
            if (split !in keys) keys.add(minOf(keys.size, commandNames.indexOf(split)), split)
            return (keys + commandNames).distinct()
        }

        private fun readHidden(prefs: SharedPreferences, selfHosted: Boolean, savedOrder: String?): Set<String> =
            hiddenCommands(savedOrder, prefs.getStringSet(scoped(HIDDEN, selfHosted), null).orEmpty())

        internal fun hiddenCommands(savedOrder: String?, storedHidden: Set<String>): Set<String> {
            val savedKeys = savedOrder?.split(',').orEmpty()
            val hidden = if (savedOrder.isNullOrEmpty()) storedHidden + hiddenByDefault
                else commandNames.filterNotTo(storedHidden.toMutableSet()) { it in savedKeys }
            // When the two old buttons were configured separately, preserve either visible action.
            return if ("EDIT" !in hidden && "EDIT" in savedKeys) {
                hidden - KeyboardCommand.IMPROVE.name
            } else hidden - "EDIT"
        }
    }
}
