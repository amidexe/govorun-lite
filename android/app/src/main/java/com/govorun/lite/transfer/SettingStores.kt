package com.govorun.lite.transfer

import android.content.Context
import android.content.SharedPreferences
import com.govorun.lite.settings.ClipboardLinkCleaningPrefs
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.*
import ru.govorun.keyboard.KeyboardTransfer

internal class SettingsChanged : Exception()

internal data class Restore(val before: Values, val after: Values, val skipped: Boolean = false) {
    fun checkCurrent(current: Values) {
        if (before.any { (key, value) -> current[key] != value }) throw SettingsChanged()
    }
}

/** A commit can change the in-memory map before reporting disk failure. Roll that store back too. */
internal class IncompleteRestore : Exception()

internal fun <T> commitChanges(actions: List<T>, apply: (T) -> Unit, revert: (T) -> Unit, finish: () -> Unit) {
    var started = 0
    try {
        for (action in actions) {
            started++
            apply(action)
        }
        finish()
    } catch (failure: Exception) {
        var complete = failure !is IncompleteRestore
        for (action in actions.take(started).asReversed()) {
            if (runCatching { revert(action) }.isFailure) complete = false
        }
        if (!complete) throw IncompleteRestore()
        throw failure
    }
}

private data class Edit(val prefs: SharedPreferences, val after: Values) {
    val before = after.keys.associateWith(prefs.all::get)
    fun write(values: Values) {
        val editor = prefs.edit()
        for ((key, value) in values) when (value) {
            null -> editor.remove(key)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> error("Unsupported preference")
        }
        check(editor.commit())
    }
}

internal class Stores(private val stores: Map<Store, SharedPreferences>) {
    fun snapshot(overrides: Values, manual: Boolean = false): Values = buildMap {
        for ((store, prefs) in stores) {
            val current = prefs.all
            for (key in SettingFields.known.keys + current.keys) {
                val field = SettingFields.find(key) ?: continue
                if (field.store != store) continue
                if (manual && field.scope == Scope.SYSTEM || !manual && field.scope == Scope.PERSONAL) continue
                val value = overrides[key] ?: current[field.source ?: key]
                if (value != null && field.accepts(value)) put(key, value)
                else if (manual && value == null && field.resettable && key in SettingFields.known) put(key, null)
            }
        }
    }

    fun apply(values: Values, finish: () -> Unit = {}) {
        val edits = stores.mapNotNull { (store, prefs) ->
            val subset = values.filterKeys { SettingFields.find(it)?.store == store }
            if (subset.isEmpty()) null else Edit(prefs, subset.mapKeys { (key, _) -> SettingFields.find(key)?.source ?: key })
        }
        commitChanges(edits, { it.write(it.after) }, { it.write(it.before) }, finish)
    }
}

/** Only the backup agent reads across the app/IME boundary directly. */
internal class SettingsStores(private val context: Context) {
    private val keyboardStores = KeyboardTransfer.forBackup(context)
    private val keyboard = keyboardStores.first
    private val stores = Stores(mapOf(
        Store.KEYBOARD to keyboard,
        Store.EMOJI to keyboardStores.second,
        Store.VOICE to GovorunPreferences.of(context, StorageKeys.PREFS_FILE),
        Store.APP to GovorunPreferences.of(context, "govorun_ui_v2"),
    ))

    fun snapshot(): Values {
        check(!GovorunPreferences.unavailable(context))
        val plain = RecordingModePrefs.isHoldPlain(context)
        val overrides = KeyboardTransfer.snapshot(keyboard) + mapOf(
            StorageKeys.Key.HEADSET_MICROPHONE to MicrophonePrefs.headset(context),
            StorageKeys.Key.BUTTON_HOLD_PLAIN to plain,
            StorageKeys.Key.VOLUME_HOLD_PLAIN to plain,
            StorageKeys.Key.CLIPBOARD_CLEAN_LINKS to ClipboardLinkCleaningPrefs.read(context),
            StorageKeys.Key.PAUSE_CHOICE to Prefs.getPauseLength(context),
            "voice_marker_mode" to VoiceMarkerPrefs.read(context).storageId,
        )
        return (stores.snapshot(overrides) - StorageKeys.Key.AUTOMATIC_MICROPHONE).also { check(!GovorunPreferences.unavailable(context)) }
    }

    fun restore(incoming: Values) {
        val values = incoming.toMutableMap()
        val legacy = values.remove(StorageKeys.Key.AUTOMATIC_MICROPHONE)
        if (legacy == true) values.putIfAbsent(StorageKeys.Key.HEADSET_MICROPHONE, true)
        val plan = prepareRestore(values, snapshot())
        if (plan.after.isEmpty()) return
        plan.checkCurrent(snapshot())
        val changes = if (StorageKeys.Key.HEADSET_MICROPHONE in plan.after)
            plan.after + (StorageKeys.Key.AUTOMATIC_MICROPHONE to null) else plan.after
        stores.apply(changes) { check(!GovorunPreferences.unavailable(context)) }
    }
}

internal fun prepareRestore(incoming: Values, local: Values, skipped: Boolean = false): Restore {
    val merged = SettingFields.mergeToolbar(incoming, local).toMutableMap()
    KeyboardTransfer.normalizeChoices(merged)
    val rows = merged.remove("symbol_row_sets") as? Set<*>
    if (rows != null) {
        val existing = (local["symbol_row_sets"] as? Set<*>).orEmpty()
        KeyboardTransfer.mergeSymbolSets(existing, rows)?.let { merged["symbol_row_sets"] = it }
    }
    // Restoring an older profile must not expose clipboard previews after a local opt-out.
    val paste = "keyboard_show_quick_paste"
    val keepPrivate = paste in merged && local[paste] == false && merged[paste] != false
    if (keepPrivate) merged.remove(paste)
    val partial = skipped || keepPrivate || incoming.any { (key, value) -> value != null && key !in merged }
    val changes = SettingFields.changes(merged, local)
    return Restore(changes.keys.associateWith(local::get), changes, partial)
}
