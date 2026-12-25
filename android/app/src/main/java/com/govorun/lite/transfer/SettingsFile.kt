package com.govorun.lite.transfer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Only break the envelope version for incompatible formats. Keep published IDs stable.
 * Missing, retired and incompatible values are independent no-ops. */
internal object SettingsFile {
    private const val VERSION = 1
    private const val KIND = "govorun.keyboard"
    const val MAX_BYTES = 128 * 1024

    fun encode(values: Values): ByteArray = encode(values, manual = false)
    fun keyboard(values: Values): ByteArray = encode(values, manual = true)

    private fun encode(values: Values, manual: Boolean): ByteArray {
        val excluded = if (manual) Scope.SYSTEM else Scope.PERSONAL
        val body = JSONObject()
        val defaults = JSONArray()
        for ((key, value) in values.toSortedMap()) {
            val field = SettingFields.find(key) ?: continue
            if (field.scope == excluded) continue
            // A file from a keyboard without personal emoji must not erase existing ones.
            if (key == "pins" && value == "" || key == "collections" && value == "[]") continue
            if (value == null) {
                if (manual && field.resettable && key in SettingFields.known) defaults.put(key)
                continue
            }
            if (!field.accepts(value)) continue
            body.put(key, if (value is Set<*>) JSONArray(value.filterIsInstance<String>().sorted()) else value)
        }
        val root = JSONObject().put("version", VERSION).put("values", body)
        if (manual) root.put("kind", KIND).put("defaults", defaults)
        return root.toString().encodeToByteArray(throwOnInvalidSequence = true).also { check(it.size <= MAX_BYTES) }
    }

    fun decode(bytes: ByteArray, manual: Boolean = false, skipped: () -> Unit = {}): Values {
        if (bytes.size !in 1..MAX_BYTES) return emptyMap()
        val root = try {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            if (!bounded(text)) return emptyMap()
            val parser = JSONTokener(text)
            val root = parser.nextValue() as? JSONObject ?: return emptyMap()
            if (parser.nextClean() != 0.toChar()) return emptyMap()
            root
        } catch (_: JSONException) {
            return emptyMap()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return emptyMap()
        }
        if (root.opt("version") != VERSION) return emptyMap()
        if (if (manual) root.opt("kind") != KIND else root.has("kind")) return emptyMap()
        val body = root.optJSONObject("values") ?: return emptyMap()
        return buildMap {
            for (key in body.keys()) {
                val field = SettingFields.find(key)
                val excluded = if (manual) Scope.SYSTEM else Scope.PERSONAL
                if (field == null || field.scope == excluded) {
                    skipped()
                    continue
                }
                val raw = body.opt(key)
                val value = when {
                    raw is JSONArray -> strings(raw)
                    field.decimal && raw is Number -> raw.toFloat()
                    else -> raw
                }
                if (value != null && field.accepts(value)) put(key, value) else skipped()
            }
            if (manual && isNotEmpty()) {
                if (!root.has("defaults")) return@buildMap
                val defaults = root.optJSONArray("defaults")?.let(::strings)
                if (defaults == null) skipped()
                for (key in defaults.orEmpty()) {
                    if (!body.has(key) && SettingFields.known[key]?.resettable == true) put(key, null) else skipped()
                }
            }
        }
    }

    // Android's recursive JSON parser accepts comments and single quotes. Restrict its
    // input before parsing to avoid stack exhaustion on untrusted documents.
    internal fun bounded(text: String): Boolean {
        var quoted = false
        var escape = false
        var depth = 0
        for (c in text) {
            if (escape) { escape = false; continue }
            if (quoted && c.code == 92) { escape = true; continue }
            if (c == '"') quoted = !quoted
            if (quoted) continue
            when (c) {
                '[', '{' -> if (++depth > 8) return false
                ']', '}' -> if (--depth < 0) return false
                '/', '#', 39.toChar(), 0.toChar() -> return false
            }
        }
        return !quoted && depth == 0
    }

    private fun strings(array: JSONArray): Set<String>? {
        val items = mutableSetOf<String>()
        for (i in 0 until array.length()) {
            if (!items.add(array.opt(i) as? String ?: return null)) return null
        }
        return items
    }
}
