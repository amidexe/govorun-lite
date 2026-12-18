// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class KeyboardClipboardStorage(context: Context) {
    data class Entry(val text: String, val copiedAt: Long)
    data class Snapshot(val entries: List<Entry> = emptyList(), val lastTimestamp: Long? = null)

    private val file = AtomicFile(File(context.noBackupFilesDir, "keyboard-clipboard-v1.json"))

    fun load(complete: (Snapshot) -> Unit) {
        io.execute {
            val result = try {
                file.openRead().use { input ->
                    if (input.channel.size() > MAX_FILE_BYTES) return@use Snapshot()
                    val root = JSONObject(input.readBytes().toString(Charsets.UTF_8))
                    val rows = root.getJSONArray("entries")
                    val entries = buildList {
                        for (index in 0 until minOf(rows.length(), KeyboardClipboardPreferences.sizes.last())) {
                            val row = rows.getJSONObject(index)
                            val text = row.getString("text")
                            val time = row.getLong("copiedAt")
                            if (time > 0 && text.length in 1..MAX_CLIPBOARD_TEXT && text.isNotBlank()) {
                                add(Entry(text, time))
                            }
                        }
                    }.distinctBy(Entry::text)
                    Snapshot(entries, root.optLong("lastTimestamp").takeIf { it > 0 })
                }
            } catch (_: IOException) {
                Snapshot()
            } catch (_: JSONException) {
                Snapshot()
            }
            main.post { complete(result) }
        }
    }

    fun save(snapshot: Snapshot) {
        io.execute {
            val rows = JSONArray()
            snapshot.entries.forEach { rows.put(JSONObject().put("text", it.text).put("copiedAt", it.copiedAt)) }
            val json = JSONObject().put("entries", rows).put("lastTimestamp", snapshot.lastTimestamp)
            val stream = try {
                file.startWrite()
            } catch (_: IOException) {
                return@execute
            }
            try {
                stream.write(json.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (_: IOException) {
                file.failWrite(stream)
            }
        }
    }

    fun clear() { io.execute { file.delete() } }

    private companion object {
        const val MAX_FILE_BYTES = 3 * 1024 * 1024L
        val io = Executors.newSingleThreadExecutor { task ->
            Thread(task, "Govorun clipboard storage").apply { isDaemon = true }
        }
        val main = Handler(Looper.getMainLooper())
    }
}
