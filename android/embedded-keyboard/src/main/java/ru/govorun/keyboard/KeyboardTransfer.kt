// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.SharedPreferences
import ru.govorun.keyboard.ui.*
import ru.govorun.keyboard.suggestions.KEY_AUTO_CORRECT
import ru.govorun.keyboard.suggestions.KEY_SPACE_COMPLETION

/** Only access these stores in the IME or from the Android backup agent. */
object KeyboardTransfer {
    private const val EMOJI = "keyboard_emoji_settings"

    // Android may reuse the warm app process for its agent after the IME committed changes.
    // Request a disk-change check only here, never on a key press or for live cross-process writes.
    @Suppress("DEPRECATION")
    fun forBackup(context: Context): Pair<SharedPreferences, SharedPreferences> {
        val appearance = context.getSharedPreferences(Appearance.FILE, Context.MODE_MULTI_PROCESS)
        val emoji = context.getSharedPreferences(EMOJI, Context.MODE_MULTI_PROCESS)
        KeyboardEmojiPreferences(context)
        return appearance to emoji
    }

    fun emojiPreferences(context: Context): SharedPreferences {
        KeyboardEmojiPreferences(context) // Resolve the pre-split store before taking a snapshot.
        return context.getSharedPreferences(EMOJI, Context.MODE_PRIVATE)
    }

    val switches = KeyboardPreferences.portableSwitches + setOf(
        "numbers", "borders", KeyboardUtilityKey.HIDE_UTILITY_KEY, EMOJI_KEY_IN_LETTERS,
        COMPACT_IN_LANDSCAPE, FLOATING_AUTO_COLLAPSE, FLOATING_LANDSCAPE_DOCK, LANDSCAPE_DOCK_FLOATING,
        KEY_DICTATION_VIBRATION, DELETE_ACCELERATION, KEY_AUTO_CORRECT, KEY_SPACE_COMPLETION,
        DELETE_DICTATION_GESTURE, KEYBOARD_PANEL_SWIPE, KeyboardClipboardPreferences.CLOSE_AFTER_PASTE,
        KeyboardClipboardPreferences.QUICK_PASTE,
    )
    val appearanceNumbers = mapOf(
        KeyboardClipboardPreferences.SIZE to KeyboardClipboardPreferences.sizes.toSet(),
        KEY_VIBRATION to setOf(0, 12),
        KeyboardPreferences.PORTRAIT_HEIGHT to KeyboardHeight.percentages.step(KeyboardHeight.STEP).toSet(),
        KeyboardPreferences.LANDSCAPE_HEIGHT to KeyboardHeight.percentages.step(KeyboardHeight.STEP).toSet(),
        KeyboardPreferences.MANUAL_BOTTOM to KeyboardPreferences.manualBottomSteps.toSet(),
        KeyboardPreferences.FONT to (KeyboardPreferences.fontPercentages.toSet() + 0),
        KeyboardPreferences.LAST_MANUAL_FONT to KeyboardPreferences.fontPercentages.toSet(),
        KeyboardTypography.WEIGHT to KeyboardTypography.weights.toSet(),
        KeyboardPreferences.SYMBOL_HOLD_MS to (0..KeyboardPreferences.MAX_SYMBOL_HOLD_MS).toSet(),
    )
    val appearanceChoices = mapOf(
        "mode" to setOf("dark", "light", "system"),
        "color" to (KeyboardStarterTheme.entries.map { it.id }.toSet() + otherThemes.keys + "dynamic"),
        HardwareKeyboardMode.PREF to HardwareKeyboardMode.entries.map { it.name }.toSet(),
        SwipeTrailSetting.PREF to SwipeTrailSetting.acceptedValues,
        KEY_RECORDING_EFFECT to RecordingHaze.entries.map { it.key }.toSet(),
        KeyboardClipboardPreferences.RETENTION to KeyboardClipboardPreferences.Retention.entries.map { it.name }.toSet(),
        KeyboardClipboardPreferences.FONT to KeyboardClipboardPreferences.Font.entries.map { it.name }.toSet(),
    )
    val positions = KeyboardCommandPosition.entries.map { it.name }.toSet()
    val commands = KeyboardCommand.entries.map { it.name }.toSet()
    val emojiSizes = EmojiSize.entries.map { it.name }.toSet()
    val shortcutIcons = ShortcutIcon.entries.map { it.name }.toSet()
    val shortcutTones = ShortcutTone.entries.map { it.name }.toSet()

    fun validSymbols(value: String) = RowConfig.decode(value) != null
    fun validSymbolSets(value: Set<*>) = value.isNotEmpty() && decodeSets(value) != null

    /** Compare restored choices in the same form that snapshot() exports.
     * Absent keys and explicit resets must keep their separate meanings. */
    fun normalizeChoices(values: MutableMap<String, Any?>) {
        val key = SwipeTrailSetting.PREF
        val raw = values[key] ?: return
        val trail = SwipeTrailSetting.canonical(raw as? String)
        if (trail == null) values.remove(key) else values[key] = trail
    }

    fun mergeSymbolSets(local: Set<*>, incoming: Set<*>): Set<String>? {
        val sets = (decodeSets(local) ?: return null).toMutableMap()
        for ((name, row) in decodeSets(incoming) ?: return null) {
            if (row in sets.values) continue
            val label = if (sets.keys.any { it.equals(name, true) }) sets.nextName() else name
            sets[label] = row
        }
        return sets.takeIf { it.hasRoom() }?.encodeSets()
    }

    /** Materialize inherited values so legacy preferences on the destination cannot take precedence. */
    fun snapshot(prefs: SharedPreferences): Map<String, Any> = buildMap {
        put(KeyboardPreferences.PORTRAIT_HEIGHT, KeyboardPreferences.height(prefs, false))
        put(KeyboardPreferences.LANDSCAPE_HEIGHT, KeyboardPreferences.height(prefs, true))
        put(KeyboardPreferences.AUTO_BOTTOM, KeyboardPreferences.automaticBottom(prefs))
        put(KeyboardPreferences.MANUAL_BOTTOM, KeyboardPreferences.manualBottom(prefs))
        put(KEY_VIBRATION, if (prefs.keyboardVibrationEnabled()) 12 else 0)
        put(KeyboardPreferences.CURSOR, KeyboardPreferences.spaceCursorEnabled(prefs))
        put(KeyboardPreferences.LANGUAGE_SWIPE, KeyboardPreferences.spaceLanguageSwipeEnabled(prefs))
        put(KeyboardPreferences.KEY_PRESS_PREVIEW, KeyboardPreferences.keyPressPreviewEnabled(prefs))
        SwipeTrailSetting.canonical(prefs.getString(SwipeTrailSetting.PREF, null))?.let { put(SwipeTrailSetting.PREF, it) }
        for (own in listOf(false, true)) {
            val suffix = if (own) "_self_hosted" else ""
            val layout = KeyboardCommandLayout.read(prefs, own)
            put("keyboard_command_order" + suffix, layout.order.joinToString(","))
            put("keyboard_commands_hidden" + suffix, layout.hidden)
            put("keyboard_commands_position" + suffix, layout.position.name)
            put("keyboard_commands_expanded" + suffix, layout.expanded)
        }
    }
}
