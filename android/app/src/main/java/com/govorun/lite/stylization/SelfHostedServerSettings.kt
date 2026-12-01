package com.govorun.lite.stylization

import android.content.Context
import android.content.SharedPreferences
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import org.json.JSONArray
import org.json.JSONObject

internal enum class StylizationServerMode {
    GOVORUN,
    SELF_HOSTED,
}

internal enum class SelfHostedReasoningEffort(val apiValue: String?) {
    DEFAULT(null), NONE("none"), LOW("low"), HIGH("high");

    companion object {
        fun fromApiValue(value: String?) = entries.firstOrNull { it.apiValue == value } ?: DEFAULT
    }
}

internal data class SelfHostedPrompt(
    val instruction: String,
    val reasoningEffort: SelfHostedReasoningEffort = SelfHostedReasoningEffort.DEFAULT,
    val name: String? = null,
) {
    fun displayName(context: Context): String = name ?: context.getString(com.govorun.lite.R.string.manual_edit_own_general_prompt)
}

internal data class SelfHostedConnection(
    val id: String,
    val name: String,
    val settings: SelfHostedServerSettings,
    val verification: String? = null,
) {
    val title get() = name.ifBlank { settings.model.ifBlank { "Свой сервер" } }
    fun accepts(candidate: SelfHostedServerSettings): Boolean =
        settings.recipient == candidate.recipient && settings.model == candidate.model.trim() &&
            settings.apiKey == candidate.apiKey.trim() && settings.reasoningEffort == candidate.reasoningEffort
}

internal data class SelfHostedServerSettings(
    val endpoint: String = "",
    val model: String = "",
    val apiKey: String = "",
    val generalPrompt: String = "",
    val acceptedRecipient: String = "",
    val proxyEnabled: Boolean = false,
    val proxyURL: String = "",
    val reasoningEffort: SelfHostedReasoningEffort = SelfHostedReasoningEffort.DEFAULT,
) {
    val recipient: String? get() = SelfHostedConsent.recipient(endpoint, proxyEnabled, proxyURL)
    val hasConsent: Boolean get() = decision().getBoolean("consent")
    val normalizedEndpoint: String? get() = SelfHostedEndpointPolicy.normalize(endpoint)
    val isComplete: Boolean get() = decision().getBoolean("complete")
    fun decision(previous: SelfHostedServerSettings? = null) = selfHostedDecision(JSONObject().put("kind", "settings")
        .put("value", wire()).put("previous", previous?.wire() ?: JSONObject.NULL))
    internal fun wire() = JSONObject().put("endpoint", normalizedEndpoint.orEmpty()).put("model", model)
        .put("key", apiKey).put("prompt", generalPrompt).put("accepted", acceptedRecipient).put("recipient", recipient)
        .put("proxyEnabled", proxyEnabled).put("proxyURL", SelfHostedProxy.normalized(proxyURL).orEmpty())

    companion object {
        const val MAX_MODEL_LENGTH = 120
        const val MAX_API_KEY_LENGTH = 4_096
        internal const val LEGACY_DEFAULT_GENERAL_PROMPT =
            "Исправь ошибки распознавания, убери повторы и расставь знаки. " +
                "Не меняй смысл. Верни только готовый текст."
    }
}

internal data class SelfHostedRoute(val connectionId: String, val settings: SelfHostedServerSettings)

internal object StylizationServerPreferences {
    private const val KEY_MODE = "stylization_server_mode_v2"
    private const val KEY_ENDPOINT = "stylization_self_hosted_endpoint_v2"
    private const val KEY_MODEL = "stylization_self_hosted_model_v2"
    private const val KEY_PROMPT = "stylization_self_hosted_prompt_v2"
    private const val KEY_PROMPT_WRITTEN = "stylization_self_hosted_prompt_written_v1"
    private const val OLD_API_KEY = "stylization_self_hosted_api_key_v2"
    private const val KEY_API_KEY = "stylization_self_hosted_api_key_v3"
    private const val KEY_STYLIZATION_ENABLED = "stylization_self_hosted_enabled_v2"
    private const val LEGACY_SELECTED_STYLE = "stylization_self_hosted_style_v2"
    private const val KEY_SELECTED_STYLE = "stylization_self_hosted_dictation_style_v1"
    private const val KEY_VERIFIED_CONFIGURATION = "stylization_self_hosted_verified_v2"
    private const val KEY_ACCEPTED_RECIPIENT = "stylization_self_hosted_consent_v1"
    private const val KEY_PROXY_ENABLED = "stylization_self_hosted_proxy_enabled_v1"
    private const val KEY_PROXY_URL = "stylization_self_hosted_proxy_url_v1"
    private const val KEY_REASONING_EFFORT = "stylization_self_hosted_reasoning_effort_v1"
    private const val KEY_CONNECTION_ID = "stylization_self_hosted_connection_id_v1"
    private const val KEY_CONNECTION_NAME = "stylization_self_hosted_connection_name_v1"
    private const val KEY_OTHER_CONNECTIONS = "stylization_self_hosted_connections_v1"
    private const val LEGACY_CONNECTION_ID = "legacy"
    private const val MODE_SELF_HOSTED = "self_hosted"
    const val GENERAL_STYLE = "general"
    const val MAX_CONNECTION_NAME_LENGTH = 40
    private val connectionKeys = listOf(KEY_ENDPOINT, KEY_MODEL, KEY_API_KEY, OLD_API_KEY,
        KEY_VERIFIED_CONFIGURATION, KEY_ACCEPTED_RECIPIENT, KEY_PROXY_ENABLED, KEY_PROXY_URL,
        KEY_REASONING_EFFORT, KEY_CONNECTION_ID, KEY_CONNECTION_NAME)

    private fun preferences(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)

    @Synchronized
    fun mode(context: Context): StylizationServerMode =
        if (preferences(context).getString(KEY_MODE, null) == MODE_SELF_HOSTED) StylizationServerMode.SELF_HOSTED
        else StylizationServerMode.GOVORUN

    @Synchronized
    fun setMode(context: Context, mode: StylizationServerMode) {
        preferences(context).edit().putString(KEY_MODE,
            if (mode == StylizationServerMode.SELF_HOSTED) MODE_SELF_HOSTED else "govorun").apply()
    }

    @Synchronized
    fun settings(context: Context): SelfHostedServerSettings {
        val prefs = preferences(context)
        prefs.getString(LEGACY_SELECTED_STYLE, null)?.let { selected ->
            val migration = selection(context, selected)
            prefs.edit().remove(LEGACY_SELECTED_STYLE).apply {
                if (!prefs.contains(KEY_SELECTED_STYLE) && !migration.isNull("migrationPrompt")) {
                    putString(KEY_PROMPT, migration.getString("migrationPrompt")).putBoolean(KEY_PROMPT_WRITTEN, true)
                }
            }.apply()
        }
        return SelfHostedServerSettings(
            endpoint = prefs.getString(KEY_ENDPOINT, "").orEmpty(),
            model = prefs.getString(KEY_MODEL, "").orEmpty(),
            apiKey = readApiKey(prefs, ::readPreviousApiKey).orEmpty(),
            generalPrompt = generalPrompt(prefs),
            acceptedRecipient = prefs.getString(KEY_ACCEPTED_RECIPIENT, "").orEmpty(),
            proxyEnabled = prefs.getBoolean(KEY_PROXY_ENABLED, false),
            proxyURL = prefs.getString(KEY_PROXY_URL, "").orEmpty(),
            reasoningEffort = SelfHostedReasoningEffort.fromApiValue(prefs.getString(KEY_REASONING_EFFORT, null)),
        )
    }

    @Synchronized
    fun saveSettings(context: Context, value: SelfHostedServerSettings): Boolean {
        val decision = value.decision(settings(context))
        if (!decision.getBoolean("complete")) return false
        val endpoint = value.normalizedEndpoint ?: return false
        return preferences(context).edit()
            .putString(KEY_ENDPOINT, endpoint)
            .putString(KEY_MODEL, decision.getString("model"))
            .putString(KEY_PROMPT, decision.getString("prompt"))
            .putBoolean(KEY_PROXY_ENABLED, value.proxyEnabled)
            .putString(KEY_PROXY_URL, value.proxyURL.trim())
            .putString(KEY_REASONING_EFFORT, value.reasoningEffort.apiValue)
            .putString(KEY_ACCEPTED_RECIPIENT, decision.getString("accepted"))
            .apply {
                if (decision.getBoolean("invalidate")) {
                    remove(KEY_VERIFIED_CONFIGURATION)
                    putBoolean(KEY_STYLIZATION_ENABLED, false)
                }
                putString(KEY_API_KEY, decision.getString("key"))
                remove(OLD_API_KEY)
            }
            .commit()
    }

    @Synchronized
    fun deleteApiKey(context: Context): Boolean = preferences(context).edit()
        .remove(KEY_API_KEY).remove(OLD_API_KEY).remove(KEY_VERIFIED_CONFIGURATION)
        .putBoolean(KEY_STYLIZATION_ENABLED, false).commit()
        .also { GovorunPreferences.forgetOld(context, StorageKeys.PREFS_FILE, listOf(KEY_API_KEY, OLD_API_KEY)) }

    @Synchronized
    fun clearServer(context: Context): Boolean = clearServer(preferences(context))
        .also { GovorunPreferences.forgetOld(context, StorageKeys.PREFS_FILE, listOf(KEY_API_KEY, OLD_API_KEY)) }

    internal fun clearServer(prefs: SharedPreferences): Boolean = prefs.edit().apply {
        (connectionKeys + listOf(KEY_PROMPT, KEY_PROMPT_WRITTEN, LEGACY_SELECTED_STYLE, KEY_SELECTED_STYLE,
            KEY_OTHER_CONNECTIONS, SelfHostedStylePresets.KEY_PRESETS)).forEach { remove(it) }
        putBoolean(KEY_STYLIZATION_ENABLED, false)
        // Keep the selected route disabled until the user explicitly chooses another route.
    }.commit()

    @Synchronized
    fun revokeConsent(context: Context) {
        preferences(context).edit().remove(KEY_ACCEPTED_RECIPIENT)
            .putBoolean(KEY_STYLIZATION_ENABLED, false).apply()
    }

    fun stylizationEnabled(context: Context): Boolean {
        val prefs = preferences(context)
        if (prefs.contains(KEY_STYLIZATION_ENABLED)) return prefs.getBoolean(KEY_STYLIZATION_ENABLED, false)
        return mode(context) == StylizationServerMode.SELF_HOSTED && resolvedPrompt(context) != null
    }

    @Synchronized
    fun migrateAutomaticChoice(context: Context) {
        val prefs = preferences(context)
        if (prefs.contains(KEY_STYLIZATION_ENABLED)) return
        val previouslyActive = mode(context) == StylizationServerMode.SELF_HOSTED && resolvedPrompt(context) != null
        setStylizationEnabled(context, previouslyActive)
    }

    @Synchronized
    fun setStylizationEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY_STYLIZATION_ENABLED, enabled).apply()
    }

    @Synchronized
    fun connections(context: Context): List<SelfHostedConnection> =
        (listOfNotNull(currentConnection(context)) + otherConnections(preferences(context))).sortedBy { it.title.lowercase() }

    fun activeConnectionTitle(context: Context): String? = currentConnection(context)?.title

    fun selectedConnectionId(context: Context): String? =
        preferences(context).getString(KEY_CONNECTION_ID, LEGACY_CONNECTION_ID)

    @Synchronized
    fun saveConnection(context: Context, id: String?, name: String, value: SelfHostedServerSettings,
                       tested: SelfHostedServerSettings? = null): Boolean {
        val prefs = preferences(context)
        val current = currentConnection(context)
        val other = otherConnections(prefs)
        val before = (listOfNotNull(current) + other).firstOrNull { it.id == id }
        if (id != null && before == null) return false
        val decision = value.decision(before?.settings)
        val endpoint = value.normalizedEndpoint ?: return false
        if (!decision.getBoolean("complete")) return false
        val draft = SelfHostedConnection(id ?: java.util.UUID.randomUUID().toString(),
            name.trim().take(MAX_CONNECTION_NAME_LENGTH), value.copy(endpoint = endpoint,
                model = decision.getString("model"), apiKey = decision.getString("key"),
                acceptedRecipient = decision.getString("accepted"), proxyURL = value.proxyURL.trim()))
        val saved = draft.copy(verification =
            if (tested != null && draft.accepts(tested) && draft.settings.hasConsent)
                SelfHostedEndpointPolicy.fingerprint(endpoint, draft.settings.model)
            else before?.verification?.takeUnless { decision.getBoolean("invalidate") })
        return writeConnections(prefs) {
            if (current != null && saved.id == current.id) {
                putCurrent(saved)
                if (decision.getBoolean("invalidate")) putBoolean(KEY_STYLIZATION_ENABLED, false)
            } else {
                putOther(other.filterNot { it.id == saved.id } + saved)
            }
        }
    }

    @Synchronized
    fun chooseConnection(context: Context, id: String?): Boolean {
        val prefs = preferences(context)
        if (id == null) return writeConnections(prefs) {
            putString(KEY_MODE, "govorun")
        }
        val current = currentConnection(context)
        val other = otherConnections(prefs)
        val chosen = (listOfNotNull(current) + other).firstOrNull { it.id == id } ?: return false
        if (!chosen.settings.isComplete || !chosen.settings.hasConsent) return false
        return writeConnections(prefs) {
            if (chosen.id != current?.id) {
                putCurrent(chosen)
                putOther(other.filterNot { it.id == id } + listOfNotNull(current))
            }
            putString(KEY_MODE, MODE_SELF_HOSTED)
        }
    }

    @Synchronized
    fun removeConnection(context: Context, id: String): Boolean {
        val prefs = preferences(context)
        val current = currentConnection(context)
        if (id == current?.id) {
            val saved = writeConnections(prefs) {
                connectionKeys.forEach(::remove)
                putString(KEY_MODE, "govorun").putBoolean(KEY_STYLIZATION_ENABLED, false)
            }
            if (saved) GovorunPreferences.forgetOld(context, StorageKeys.PREFS_FILE, listOf(KEY_API_KEY, OLD_API_KEY))
            return saved
        }
        val other = otherConnections(prefs)
        val remaining = other.filterNot { it.id == id }
        return remaining.size != other.size && writeConnections(prefs) { putOther(remaining) }
    }

    @Synchronized
    fun saveGeneralPrompt(context: Context, instruction: String): Boolean {
        val prompt = instruction.trim()
        if (prompt.length < 3) return false
        val prefs = preferences(context)
        val existingChoice = selectedStyle(context).takeIf { it.startsWith("custom:") }
        val automatic = stylizationEnabled(context)
        return writeConnections(prefs, listOf(KEY_PROMPT, KEY_PROMPT_WRITTEN, KEY_SELECTED_STYLE, KEY_STYLIZATION_ENABLED)) {
            putBoolean(KEY_STYLIZATION_ENABLED, automatic)
            putString(KEY_PROMPT, prompt).putBoolean(KEY_PROMPT_WRITTEN, true)
            if (existingChoice != null) putString(KEY_SELECTED_STYLE, existingChoice)
        }
    }

    @Synchronized
    fun selfHostedRoute(context: Context, manualEdit: Boolean = false): SelfHostedRoute? {
        if (mode(context) != StylizationServerMode.SELF_HOSTED || !manualEdit && !stylizationEnabled(context)) return null
        val value = settings(context)
        return SelfHostedRoute(selectedConnectionId(context).orEmpty(), value).takeIf { value.isComplete && value.hasConsent }
    }

    private fun currentConnection(context: Context): SelfHostedConnection? {
        val prefs = preferences(context)
        val saved = settings(context)
        if (saved.endpoint.isBlank() && saved.model.isBlank()) return null
        return SelfHostedConnection(prefs.getString(KEY_CONNECTION_ID, LEGACY_CONNECTION_ID).orEmpty(),
            prefs.getString(KEY_CONNECTION_NAME, "").orEmpty(), saved, prefs.getString(KEY_VERIFIED_CONFIGURATION, null))
    }

    private fun otherConnections(prefs: SharedPreferences): List<SelfHostedConnection> {
        val array = runCatching { JSONArray(prefs.getString(KEY_OTHER_CONNECTIONS, "[]")) }.getOrElse { JSONArray() }
        val generalPrompt = generalPrompt(prefs)
        return (0 until array.length()).mapNotNull { index ->
            val profile = array.optJSONObject(index) ?: return@mapNotNull null
            val id = profile.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            SelfHostedConnection(id, profile.optString("name"), SelfHostedServerSettings(
                endpoint = profile.optString("endpoint"), model = profile.optString("model"),
                apiKey = profile.optString("key"), generalPrompt = generalPrompt,
                acceptedRecipient = profile.optString("accepted"), proxyEnabled = profile.optBoolean("proxyEnabled"),
                proxyURL = profile.optString("proxyURL"),
                reasoningEffort = SelfHostedReasoningEffort.fromApiValue(profile.optString("effort"))),
                profile.optString("verification").takeIf(String::isNotEmpty))
        }
    }

    private fun SharedPreferences.Editor.putOther(connections: List<SelfHostedConnection>) {
        val array = JSONArray()
        for ((id, name, settings, verification) in connections) array.put(JSONObject()
            .put("id", id).put("name", name).put("endpoint", settings.endpoint).put("model", settings.model)
            .put("key", settings.apiKey).put("accepted", settings.acceptedRecipient)
            .put("proxyEnabled", settings.proxyEnabled).put("proxyURL", settings.proxyURL)
            .put("effort", settings.reasoningEffort.apiValue).put("verification", verification))
        putString(KEY_OTHER_CONNECTIONS, array.toString())
    }

    // The last selected connection stays in the legacy slots for the processing path and older readers.
    private fun SharedPreferences.Editor.putCurrent(connection: SelfHostedConnection) {
        val (id, name, settings, verification) = connection
        putString(KEY_CONNECTION_ID, id).putString(KEY_CONNECTION_NAME, name)
            .putString(KEY_ENDPOINT, settings.endpoint).putString(KEY_MODEL, settings.model)
            .putString(KEY_API_KEY, settings.apiKey).remove(OLD_API_KEY)
            .putString(KEY_ACCEPTED_RECIPIENT, settings.acceptedRecipient)
            .putBoolean(KEY_PROXY_ENABLED, settings.proxyEnabled).putString(KEY_PROXY_URL, settings.proxyURL)
            .putString(KEY_REASONING_EFFORT, settings.reasoningEffort.apiValue)
            .putString(KEY_VERIFIED_CONFIGURATION, verification)
    }

    private fun writeConnections(prefs: SharedPreferences,
                                 keys: List<String> = connectionKeys + listOf(KEY_OTHER_CONNECTIONS, KEY_MODE, KEY_STYLIZATION_ENABLED),
                                 update: SharedPreferences.Editor.() -> Unit): Boolean {
        val before = prefs.all.filterKeys { it in keys }
        if (prefs.edit().apply(update).commit()) return true
        // The document adapter may already have updated memory when the durable write fails.
        val current = prefs.all
        val changed = keys.filter { current[it] != before[it] }
        if (changed.isNotEmpty()) prefs.edit().apply {
            for (key in changed) when (val value = before[key]) {
                is String -> putString(key, value)
                is Boolean -> putBoolean(key, value)
                else -> remove(key)
            }
        }.apply()
        return false
    }

    fun selectedStyle(context: Context): String = selectedPrompt(context).getString("selected")

    private fun generalPrompt(prefs: SharedPreferences): String {
        val saved = prefs.getString(KEY_PROMPT, "").orEmpty()
        return if (saved == SelfHostedServerSettings.LEGACY_DEFAULT_GENERAL_PROMPT &&
            !prefs.getBoolean(KEY_PROMPT_WRITTEN, false)) "" else saved
    }

    private fun selectedPrompt(context: Context) = selection(context, useFirstSaved = true)

    private fun selection(context: Context, selected: String? = preferences(context).getString(KEY_SELECTED_STYLE, GENERAL_STYLE),
                          id: String? = null, useFirstSaved: Boolean = false,
                          catalog: JSONArray = SelfHostedStylePresets.catalog(context)) =
        selfHostedDecision(JSONObject().put("kind", "selection").put("selected", selected)
            .put("items", catalog).put("prompt", generalPrompt(preferences(context)))
            .put("id", id).put("useFirstSaved", useFirstSaved))

    @Synchronized
    fun chooseDictationPrompt(context: Context, id: String?, updateEnabled: Boolean = true): Boolean {
        if (mode(context) != StylizationServerMode.SELF_HOSTED) return false
        if (id != null && (selfHostedRoute(context, manualEdit = true) == null || resolvedPrompt(context, id) == null)) return false
        val keys = if (updateEnabled) listOf(KEY_SELECTED_STYLE, KEY_STYLIZATION_ENABLED) else listOf(KEY_SELECTED_STYLE)
        return writeConnections(preferences(context), keys) {
            if (id != null) putString(KEY_SELECTED_STYLE, if (id == GENERAL_STYLE) id else "custom:$id")
            if (updateEnabled) putBoolean(KEY_STYLIZATION_ENABLED, id != null)
        }
    }

    fun selectGeneral(context: Context) {
        preferences(context).edit().putString(KEY_SELECTED_STYLE, GENERAL_STYLE).apply()
    }

    fun selectCustom(context: Context, id: String): Boolean {
        if (!selection(context, id = id).getBoolean("canSelect")) return false
        preferences(context).edit().putString(KEY_SELECTED_STYLE, "custom:$id").apply()
        return true
    }

    fun resolvedPrompt(context: Context, presetId: String? = null): SelfHostedPrompt? {
        val catalog = SelfHostedStylePresets.catalog(context)
        val value = when (presetId) {
            null -> selection(context, useFirstSaved = true, catalog = catalog)
            GENERAL_STYLE -> selection(context, GENERAL_STYLE, catalog = catalog)
            else -> selection(context, "custom:$presetId", catalog = catalog)
        }
        if (value.isNull("instruction")) return null
        val selected = value.getString("selected")
        val name = if (selected == GENERAL_STYLE) null else {
            val id = selected.removePrefix("custom:")
            (0 until catalog.length()).asSequence().map(catalog::getJSONObject)
                .firstOrNull { it.getString("id") == id }?.getString("name")
        }
        return SelfHostedPrompt(value.getString("instruction"),
            SelfHostedReasoningEffort.fromApiValue(value.optString("reasoningEffort")), name)
    }

    @Synchronized
    fun markVerified(context: Context): Boolean {
        val prefs = preferences(context)
        val value = settings(context)
        val fingerprint = SelfHostedEndpointPolicy.fingerprint(value.endpoint, value.model) ?: return false
        return writeConnections(prefs) { putString(KEY_VERIFIED_CONFIGURATION, fingerprint) }
    }

    fun isVerified(context: Context): Boolean {
        val value = settings(context)
        val fingerprint = SelfHostedEndpointPolicy.fingerprint(value.endpoint, value.model)
            ?: return false
        return preferences(context).getString(KEY_VERIFIED_CONFIGURATION, null) == fingerprint
    }

    internal fun readApiKey(prefs: SharedPreferences, decrypt: (String) -> String?): String? {
        prefs.getString(KEY_API_KEY, null)?.let { return it }
        val previous = prefs.getString(OLD_API_KEY, null) ?: return null
        val key = decrypt(previous) ?: return null
        // Leave the original intact unless the replacement is durably saved.
        prefs.edit().putString(KEY_API_KEY, key).commit()
        return key
    }

    private fun readPreviousApiKey(raw: String): String? = runCatching {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey("govorun_self_hosted_api_key_v2", null) as? javax.crypto.SecretKey
            ?: return null
        val joined = android.util.Base64.decode(raw, android.util.Base64.NO_WRAP)
        require(joined.size > 12)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key,
            javax.crypto.spec.GCMParameterSpec(128, joined.copyOfRange(0, 12)))
        String(cipher.doFinal(joined.copyOfRange(12, joined.size)), Charsets.UTF_8)
    }.getOrNull()

}
