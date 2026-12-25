package com.govorun.lite.transfer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONTokener
import java.util.UUID

/** Personal data for keyboard files only. Do not copy arbitrary additional properties or recents. */
internal object EmojiFile {
    private val properties = setOf("id", "title", "items", "icon", "enabled")
    private val iconId = Regex("[a-zA-Z0-9_-]{1,64}")

    fun items(value: String): Boolean {
        if (value.isEmpty()) return true
        if (value.length > 32768) return false
        val entries = value.split('|')
        return entries.size <= 4096 && entries.all { item ->
            item.length in 1..64 && item.none { it.isWhitespace() || it.isISOControl() }
        }
    }

    fun collections(value: String): Boolean {
        if (value.length > SettingsFile.MAX_BYTES || !SettingsFile.bounded(value)) return false
        return try {
            val reader = JSONTokener(value)
            val array = reader.nextValue() as? JSONArray ?: return false
            if (reader.nextClean() != 0.toChar()) return false
            val ids = mutableSetOf<String>()
            array.length() <= 256 && (0 until array.length()).all { i ->
                val row = array.optJSONObject(i) ?: return false
                val id = row.opt("id") as? String ?: return false
                val title = row.opt("title") as? String ?: return false
                val icon = row.opt("icon")
                row.keys().asSequence().all { it in properties } && ids.add(id) &&
                    id.length == 36 && UUID.fromString(id).toString() == id &&
                    title.length in 1..256 && title.none { it.isISOControl() } &&
                    (icon == null || icon is String && iconId.matches(icon)) &&
                    row.opt("enabled") is Boolean && items(row.opt("items") as? String ?: return false)
            }
        } catch (_: JSONException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}
