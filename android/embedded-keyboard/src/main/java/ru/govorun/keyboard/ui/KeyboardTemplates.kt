// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

internal data class KeyboardTemplate(val id: String, val text: String, val alias: String)

internal const val MAX_TEMPLATE_ALIAS = 32

private const val TYPOGRAPHIC_DASHES = "\u2010\u2011\u2012\u2013\u2014\u2212"
private val aliasDashes = Regex("[$TYPOGRAPHIC_DASHES]")

internal fun Char.isTemplateAliasCharacter() =
    isLetterOrDigit() || this == '_' || this == '-' || this in TYPOGRAPHIC_DASHES

/** The contents of a saved template live in the IME process and in its private no-backup directory. */
internal class KeyboardTemplates private constructor(directory: File) {
    enum class Save { SAVED, INVALID, ALIAS_TAKEN, FULL, MISSING }

    private val file = AtomicFile(File(directory, "keyboard-templates.json"))
    @Volatile private var entries: List<KeyboardTemplate>? = null

    val loaded: Boolean get() = entries != null

    fun current(): List<KeyboardTemplate> = entries.orEmpty()

    val hasAliases: Boolean get() = entries?.any { it.alias.isNotEmpty() } == true

    fun findAlias(alias: String): KeyboardTemplate? {
        val key = alias.replace(aliasDashes, "-")
        return entries?.firstOrNull { it.alias.isNotEmpty() && it.alias.equals(key, ignoreCase = true) }
    }

    @Synchronized
    fun read(): List<KeyboardTemplate> {
        entries?.let { return it }
        val json = try {
            file.openRead().use { input ->
                require(input.channel.size() <= MAX_FILE_BYTES)
                val bytes = input.readBytes()
                require(bytes.size <= MAX_FILE_BYTES)
                JSONArray(bytes.toString(Charsets.UTF_8))
            }
        } catch (_: FileNotFoundException) {
            JSONArray()
        }
        require(json.length() <= MAX_TEMPLATES)
        val decoded = List(json.length()) { index ->
            val value = json.getJSONObject(index)
            KeyboardTemplate(value.getString("id"), value.getString("text"), value.getString("alias")).also {
                require(it.id.length in 1..64 && valid(it.text, it.alias))
            }
        }
        require(decoded.map(KeyboardTemplate::id).distinct().size == decoded.size)
        val aliases = decoded.map(KeyboardTemplate::alias).filter(String::isNotEmpty)
        require(aliases.withIndex().none { (index, alias) ->
            aliases.take(index).any { it.equals(alias, ignoreCase = true) }
        })
        return decoded.also { entries = it }
    }

    @Synchronized
    fun save(id: String?, text: String, aliasInput: String): Save {
        val alias = aliasInput.trim().replace(aliasDashes, "-")
        if (!valid(text, alias)) return Save.INVALID
        val old = read()
        if (alias.isNotEmpty() && old.any { it.id != id && it.alias.equals(alias, ignoreCase = true) }) {
            return Save.ALIAS_TAKEN
        }
        if (id != null && old.none { it.id == id }) return Save.MISSING
        if (id == null && old.size >= MAX_TEMPLATES) return Save.FULL
        val updated = KeyboardTemplate(id ?: UUID.randomUUID().toString(), text, alias)
        write(if (id == null) listOf(updated) + old else old.map { if (it.id == id) updated else it })
        return Save.SAVED
    }

    @Synchronized
    fun pin(texts: List<String>): Save {
        val old = read()
        val known = old.mapTo(hashSetOf(), KeyboardTemplate::text)
        val fresh = texts.distinct().filterNot(known::contains)
        if (fresh.any { !valid(it, "") }) return Save.INVALID
        if (old.size + fresh.size > MAX_TEMPLATES) return Save.FULL
        if (fresh.isNotEmpty()) write(fresh.map { KeyboardTemplate(UUID.randomUUID().toString(), it, "") } + old)
        return Save.SAVED
    }

    @Synchronized
    fun remove(ids: Set<String>): Save {
        if (ids.isEmpty()) return Save.SAVED
        val old = read()
        val kept = old.filterNot { it.id in ids }
        if (kept.size != old.size) write(kept)
        return Save.SAVED
    }

    private fun write(items: List<KeyboardTemplate>) {
        val json = JSONArray()
        items.forEach { json.put(JSONObject().put("id", it.id).put("text", it.text).put("alias", it.alias)) }
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        entries = items
    }

    private fun valid(text: String, alias: String) =
        text.length in 1..MAX_CLIPBOARD_TEXT && text.isNotBlank() &&
            alias.length <= MAX_TEMPLATE_ALIAS && alias.all(Char::isTemplateAliasCharacter)

    companion object {
        const val MAX_TEMPLATES = 60
        private const val MAX_FILE_BYTES = 2 * 1024 * 1024
        private var instance: KeyboardTemplates? = null

        @Synchronized
        fun get(context: Context): KeyboardTemplates =
            instance ?: KeyboardTemplates(context.noBackupFilesDir).also { instance = it }
    }
}
