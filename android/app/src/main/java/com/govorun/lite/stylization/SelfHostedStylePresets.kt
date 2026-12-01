package com.govorun.lite.stylization

import android.content.Context
import android.content.SharedPreferences
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import org.json.JSONArray
import org.json.JSONObject

/** Current local-only storage binding; Core owns category admission/mutations. */
internal object SelfHostedStylePresets {
    internal const val KEY_PRESETS = "stylization_self_hosted_presets_v1"
    const val KEYBOARD_STYLE_PREFIX = "own:"
    const val GENERAL_ID = KEYBOARD_STYLE_PREFIX + StylizationServerPreferences.GENERAL_STYLE
    const val MAX_PRESETS = 4
    const val MAX_NAME_CHARS = 24

    fun list(context: Context): List<CustomStylePreset> = CustomStyleBinding.presets(catalog(context))

    @Synchronized
    fun catalog(context: Context): JSONArray = runCatching {
        val values = preferences(context).getString(KEY_PRESETS, null)
        decision(values, JSONObject()).getJSONArray("items")
    }.getOrElse { JSONArray() }

    @Synchronized
    fun save(
        context: Context, id: String?, name: String, instruction: String,
        reasoningEffort: SelfHostedReasoningEffort = SelfHostedReasoningEffort.DEFAULT,
    ): CustomStylePreset? = runCatching {
        val prefs = preferences(context)
        val previous = prefs.getString(KEY_PRESETS, null)
        val result = decision(previous, JSONObject().put("id", id).put("newId", "own_${java.util.UUID.randomUUID()}")
            .put("name", name).put("instruction", instruction).put("reasoningEffort", reasoningEffort.apiValue))
        val preset = result.optJSONObject("preset")?.let(CustomStyleBinding::preset) ?: return null
        preset.takeIf { store(prefs, previous, result.getJSONArray("items")) }
    }.getOrNull()

    @Synchronized
    fun delete(context: Context, id: String): Boolean = runCatching {
        val prefs = preferences(context)
        val previous = prefs.getString(KEY_PRESETS, null)
        val result = decision(previous, JSONObject().put("id", id).put("delete", true))
        store(prefs, previous, result.getJSONArray("items"))
    }.getOrDefault(false)

    private fun decision(values: String?, command: JSONObject): JSONObject = selfHostedDecision(command
        .put("kind", "presets").put("items", JSONArray(values ?: "[]")))

    private fun store(prefs: SharedPreferences, previous: String?, values: JSONArray): Boolean {
        if (prefs.edit().putString(KEY_PRESETS, values.toString()).commit()) return true
        // Restore the previous in-memory catalog if the document write failed.
        prefs.edit().putString(KEY_PRESETS, previous).apply()
        return false
    }

    private fun preferences(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
}
