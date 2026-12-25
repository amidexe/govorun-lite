package com.govorun.lite.transfer

import com.govorun.lite.model.settings.UiThemeMode
import com.govorun.lite.model.settings.VoiceMarkerMode
import com.govorun.lite.overlay.BirdColors
import com.govorun.lite.util.ModelUnloadPrefs
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.RecordingModePrefs
import com.govorun.lite.util.StorageKeys.Key
import ru.govorun.keyboard.KeyboardTransfer as Keyboard

internal enum class Store { KEYBOARD, EMOJI, VOICE, APP }
internal enum class Scope { SYSTEM, KEYBOARD, PERSONAL }
internal data class Field(
    val store: Store,
    val decimal: Boolean = false,
    val scope: Scope = if (store == Store.KEYBOARD || store == Store.EMOJI) Scope.KEYBOARD else Scope.SYSTEM,
    val source: String? = null,
    val accepts: (Any) -> Boolean,
) {
    // Only fixed, ordinary preferences can be explicitly reset to their factory default.
    val resettable get() = scope == Scope.KEYBOARD && source == null
}
internal typealias Values = Map<String, Any?>

/**
 * Stable IDs, never a dump of a preferences file. Missing IDs are no-ops.
 * Retire IDs without recycling them. Adding or removing a field does not change the file version.
 * Old names belong here if a storage key is renamed. Switches register at their declaration. Complex settings also validate their value here.
 */
internal object SettingFields {
    private val id = Regex("[a-zA-Z0-9._:-]{1,128}")
    private fun order(value: Any) = value is String && value.length <= 8192 &&
        (value.isEmpty() || value.split(',').let { keys ->
            keys.size <= 128 && keys.all(id::matches) && keys.distinct().size == keys.size
        })
    private fun flags(store: Store) = Field(store) { it is Boolean }
    private fun choice(store: Store, options: Set<String>) =
        Field(store) { it is String && it in options }
    private const val SHORTCUT = "keyboard_edit_style_shortcut."
    private val shortcut = flags(Store.KEYBOARD)
    private val toolbar = buildMap {
        for (suffix in listOf("", "_self_hosted")) {
            put("keyboard_command_order" + suffix, Field(Store.KEYBOARD, accepts = ::order))
            put("keyboard_commands_position" + suffix, choice(Store.KEYBOARD, Keyboard.positions))
            put("keyboard_commands_expanded" + suffix, shortcut)
            put("keyboard_commands_hidden" + suffix, Field(Store.KEYBOARD) {
                it is Set<*> && it.all { item -> item is String && id.matches(item) }
            })
        }
    }

    val known: Map<String, Field> = buildMap {
        val keys = flags(Store.KEYBOARD)
        for (key in Keyboard.switches) put(key, keys)
        for ((key, choices) in Keyboard.appearanceChoices)
            put(key, choice(Store.KEYBOARD, choices))
        for ((key, numbers) in Keyboard.appearanceNumbers)
            put(key, Field(Store.KEYBOARD) { it is Int && it in numbers })
        put("symbol_row_pinned", shortcut)
        put("landscape_symbol_row", shortcut)
        put("symbol_row_custom", Field(Store.KEYBOARD) {
            it is String && Keyboard.validSymbols(it)
        })
        put("symbol_row_sets", Field(Store.KEYBOARD) {
            it is Set<*> && Keyboard.validSymbolSets(it)
        })
        put("keyboard_edit_style_order", Field(Store.KEYBOARD, accepts = ::order))
        putAll(toolbar)
        put("emoji_size", choice(Store.EMOJI, Keyboard.emojiSizes))
        put("show_recents", flags(Store.EMOJI))
        put("hidden_categories", Field(Store.EMOJI) {
            it is Set<*> && it.all { item -> item is String && id.matches(item) }
        })

        put("pins", Field(Store.EMOJI, scope = Scope.PERSONAL) { it is String && EmojiFile.items(it) })
        put("collections", Field(Store.EMOJI, scope = Scope.PERSONAL) { it is String && EmojiFile.collections(it) })
        put("disable_learning", Field(Store.KEYBOARD, source = "learn_words") { it == false })
        put("forget_last_dictation", Field(Store.VOICE, source = Key.REMEMBER_LAST_DICTATION) { it == false })
        put("offline_only", Field(Store.VOICE, source = Key.OFFLINE_MODE) { it == true })

        val keyboardFlags = setOf(Key.CLIPBOARD_CLEAN_LINKS, Key.FULL_KEYBOARD_IN_SEARCH, Key.KEYBOARD_COMPACT_ON_VOLUME_HOLD)
        for (key in Key.portableSwitches) {
            val scope = if (key in keyboardFlags) Scope.KEYBOARD else Scope.SYSTEM
            put(key, Field(Store.VOICE, scope = scope) { it is Boolean })
        }
        put("keyboard_bird_on_left", Field(Store.VOICE, scope = Scope.KEYBOARD) { it is Boolean })
        put(Key.AUTOMATIC_MICROPHONE, flags(Store.VOICE)) // decode historical snapshots
        fun voiceChoice(key: String, values: Collection<String>) =
            put(key, choice(Store.VOICE, values.toSet()))
        voiceChoice("recording_interaction_mode_v2", listOf(RecordingModePrefs.AFTER_PAUSE, RecordingModePrefs.REPEAT_TAP))
        voiceChoice("voice_marker_mode", VoiceMarkerMode.entries.map { it.storageId })
        voiceChoice(Key.PAUSE_CHOICE, listOf(Prefs.PAUSE_AUTO, Prefs.PAUSE_SHORT, Prefs.PAUSE_MEDIUM, Prefs.PAUSE_LONG))
        voiceChoice(Key.BUBBLE_COLOR, BirdColors.ids)
        voiceChoice(Key.BUBBLE_SIDE, listOf(Prefs.BUBBLE_SIDE_LEFT, Prefs.BUBBLE_SIDE_RIGHT))
        put(Key.AUTO_STOP_MINUTES, Field(Store.VOICE) {
            it is Int && it in listOf(0, 5, 10, 15, 60, 180)
        })
        put(Key.MODEL_UNLOAD_MINUTES, Field(Store.VOICE) { it is Int && it in ModelUnloadPrefs.options })
        put(Key.BUBBLE_EDGE_MARGIN, Field(Store.VOICE) {
            it is Int && it in Prefs.BUBBLE_EDGE_MARGIN_MIN..Prefs.BUBBLE_EDGE_MARGIN_MAX
        })
        for (key in listOf(Key.BUBBLE_ALPHA, Key.BUBBLE_RECORDING_ALPHA, Key.BUBBLE_SIZE)) {
            val range = if (key == Key.BUBBLE_SIZE) Prefs.BUBBLE_SIZE_MIN..Prefs.BUBBLE_SIZE_MAX else 0f..1f
            put(key, Field(Store.VOICE, decimal = true) { it is Float && it in range })
        }
        put("theme_mode", choice(Store.APP, UiThemeMode.entries.map { it.id }.toSet()))
        put("dynamic_color_enabled", flags(Store.APP))
    }

    fun find(key: String): Field? {
        known[key]?.let { return it }
        if (!key.startsWith(SHORTCUT)) return null
        val suffix = key.removePrefix(SHORTCUT)
        if (!id.matches(suffix.removePrefix("tone.").removePrefix("icon."))) return null
        return when {
            suffix.startsWith("icon.") -> choice(Store.KEYBOARD, Keyboard.shortcutIcons)
            suffix.startsWith("tone.") -> choice(Store.KEYBOARD, Keyboard.shortcutTones)
            else -> shortcut
        }
    }

    fun changes(merged: Values, current: Values): Values {
        val changes = merged.filterTo(mutableMapOf()) { (key, value) -> current[key] != value }
        // A saved order changes the defaults for hidden buttons and the five-button limit.
        // A missing second order inherits the first panel. Persist both layouts together,
        // retaining the current choice for fields absent from a partial backup.
        if (changes.keys.any(toolbar::containsKey)) {
            for (key in toolbar.keys) {
                if (key in merged) changes[key] = merged[key]
                else if (key in current) changes[key] = current[key]
            }
        }
        return changes
    }

    /** Restore the commands known at the time of export without changing newer buttons. */
    fun mergeToolbar(incoming: Values, current: Values): Values = incoming.toMutableMap().apply {
        for (suffix in listOf("", "_self_hosted")) {
            val orderKey = "keyboard_command_order" + suffix
            val hiddenKey = "keyboard_commands_hidden" + suffix
            val saved = (incoming[orderKey] as? String)?.split(',') ?: continue
            val local = (current[orderKey] as? String)?.split(',').orEmpty()
            val supported = Keyboard.commands + local.filter { it.startsWith("style:") } +
                saved.filter { it.startsWith("style:") && incoming[SHORTCUT + it.removePrefix("style:")] == true }
            val restore = saved.filter { it in supported }
            if (restore.isEmpty()) {
                remove(orderKey)
                remove(hiddenKey)
                continue
            }
            put(orderKey, (restore + local.filterNot { it in restore }).distinct().joinToString(","))
            val hidden = incoming[hiddenKey] as? Set<*> ?: continue
            val keep = (current[hiddenKey] as? Set<*>).orEmpty().filterIsInstance<String>() - restore.toSet()
            put(hiddenKey, (keep + hidden.filterIsInstance<String>().filter { it in restore }).toSet())
        }
    }
}
