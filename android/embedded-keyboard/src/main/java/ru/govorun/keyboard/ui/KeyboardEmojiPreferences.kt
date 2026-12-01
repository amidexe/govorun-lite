package ru.govorun.keyboard.ui

import android.content.Context
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import ru.govorun.keyboard.Appearance

internal data class EmojiCollection(
    val id: String,
    val title: String,
    val items: List<String> = emptyList(),
    val enabled: Boolean = true,
)

internal class KeyboardEmojiPreferences(context: Context) {
    private val appearance = Appearance.prefs(context)
    private val settings = context.getSharedPreferences("keyboard_emoji_settings", Context.MODE_PRIVATE)

    init {
        if (!settings.contains("initialized")) {
            val legacyHidden = appearance.getStringSet("emoji_hidden_groups", null)
            val hidden = if (legacyHidden == null) {
                emptySet()
            } else {
                legacyHidden.filterNot { '/' in it }.toSet() +
                    if ("smileys" in legacyHidden || "smileys/hearts-emotions" in legacyHidden) setOf("reactions") else emptySet()
            }
            settings.edit().putStringSet("hidden_categories", hidden)
                .putString("pins", appearance.getString("emoji_pins", "").orEmpty())
                .putBoolean("initialized", true).apply()
        }
    }

    val hidden get() = settings.getStringSet("hidden_categories", emptySet()).orEmpty().toSet()
    val pins get() = parseItems(settings.getString("pins", "").orEmpty())
    val recent get() = parseItems(appearance.getString("recent", "").orEmpty())
    val collections: List<EmojiCollection>
        get() {
            val array = runCatching { JSONArray(settings.getString("collections", "[]")) }.getOrElse { JSONArray() }
            return (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                val title = item.optString("title")
                if (id.isBlank() || title.isBlank()) return@mapNotNull null
                EmojiCollection(id, title, parseItems(item.optString("items")), item.optBoolean("enabled", true))
            }
        }

    fun setCategory(category: EmojiCategory, enabled: Boolean) {
        val next = if (enabled) hidden - category.id else hidden + category.id
        settings.edit().putStringSet("hidden_categories", next).apply()
    }

    fun setPins(values: List<String>) {
        settings.edit().putString("pins", values.distinct().joinToString("|")).apply()
    }

    fun togglePin(emoji: String) = setPins(toggleEmojiItem(pins, emoji))

    fun addCollection(title: String): EmojiCollection {
        val collection = EmojiCollection(UUID.randomUUID().toString(), title)
        storeCollections(collections + collection)
        return collection
    }

    fun saveCollection(collection: EmojiCollection) =
        storeCollections(collections.map { if (it.id == collection.id) collection else it })

    fun deleteCollection(id: String) = storeCollections(collections.filterNot { it.id == id })

    fun record(emoji: String) {
        val values = (listOf(emoji) + recent.filterNot { it == emoji }).take(18)
        appearance.edit().putString("recent", values.joinToString("|")).apply()
    }

    private fun storeCollections(values: List<EmojiCollection>) {
        val array = JSONArray()
        for (value in values) array.put(JSONObject()
            .put("id", value.id).put("title", value.title).put("items", value.items.distinct().joinToString("|"))
            .put("enabled", value.enabled))
        settings.edit().putString("collections", array.toString()).apply()
    }

    private fun parseItems(value: String) = value.split('|').filter { it.isNotEmpty() }.distinct()
}

internal fun toggleEmojiItem(items: List<String>, emoji: String) =
    if (emoji in items) items - emoji else items + emoji

internal fun moveEmojiItem(items: List<String>, item: String, target: String): List<String> {
    val from = items.indexOf(item)
    val to = items.indexOf(target)
    if (from < 0 || to < 0 || from == to) return items
    return items.toMutableList().apply {
        removeAt(from)
        add(to, item)
    }
}
