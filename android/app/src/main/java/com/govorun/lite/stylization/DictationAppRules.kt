package com.govorun.lite.stylization

import android.content.Context
import android.view.inputmethod.EditorInfo
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import org.json.JSONObject

/** The chat shortcut and individual choices have independent ownership. */
internal object DictationAppRules {
    private const val CHATS = "automatic_dictation_chat_packages"
    private const val OFF = "automatic_dictation_excluded_packages"
    private fun prefs(context: Context) = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
    fun connection(context: Context): String? = if (ManualTextStyles.usesOwnServer(context))
        StylizationServerPreferences.selectedConnectionId(context).orEmpty() else null
    private fun key(base: String, connection: String?) = if (connection == null) base else "$base:$connection"
    fun chats(context: Context): Set<String> = prefs(context).getStringSet(key(CHATS, connection(context)), emptySet()).orEmpty()
    fun setChats(context: Context, packages: Set<String>) {
        prefs(context).edit().putStringSet(key(CHATS, connection(context)), packages.toSet()).apply()
        changed(context)
    }
    fun individualOff(context: Context): Set<String> = connection(context)?.let { id ->
        prefs(context).getStringSet(key(OFF, id), emptySet()).orEmpty()
    } ?: officialExclusions(context)

    private fun officialExclusions(context: Context) = prefs(context).getStringSet(OFF, emptySet()).orEmpty() +
        StylizationStylePreferences.appProfiles(context).filterValues { it.styleValue == "off" }.keys

    private fun ownKey(id: String) = "automatic_dictation_styles:$id"
    private fun ownRules(context: Context, id: String): Map<String, String> {
        val data = runCatching { JSONObject(prefs(context).getString(ownKey(id), "{}") ?: "{}") }.getOrElse { JSONObject() }
        return data.keys().asSequence().associateWith { data.getString(it) }
    }
    fun ownPrompts(context: Context): Map<String, String> = connection(context)?.let { ownRules(context, it) }.orEmpty()

    @Synchronized
    fun save(context: Context, app: String, value: String?) {
        val editor = prefs(context).edit()
        val id = connection(context)
        val exclusionsKey = key(OFF, id)
        val off = prefs(context).getStringSet(exclusionsKey, emptySet()).orEmpty()
        if (id != null) {
            val rules = JSONObject(ownRules(context, id))
            if (value == null) rules.remove(app) else if (value != "off") rules.put(app, value)
            editor.putStringSet(exclusionsKey, if (value == "off") off + app else off - app)
            editor.putString(ownKey(id), rules.toString())
        } else {
            editor.putStringSet(exclusionsKey, off - app)
            val previous = StylizationStylePreferences.appProfiles(context)[app] ?: ApplicationStyleProfile()
            val profile = value?.let { previous.copy(styleValue = it) }
            StylizationStylePreferences.setAppProfile(context, app, profile)
        }
        editor.apply()
        changed(context)
    }

    fun target(context: Context, info: EditorInfo): String {
        val gemini = DictationAppExclusions.GEMINI
        if (info.packageName == gemini || !DictationAppExclusions.excludes(context, info, setOf(gemini)))
            return info.packageName
        val specific = if (ManualTextStyles.usesOwnServer(context)) gemini in ownPrompts(context)
            else gemini in StylizationStylePreferences.appProfiles(context)
        return if (specific) gemini else info.packageName
    }

    private fun changed(context: Context) {
        (context.applicationContext as? com.govorun.lite.LiteApp)?.keyboardSettingsChanged()
    }
}
