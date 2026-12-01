// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Sparse alternate spellings indexed by canonical dictionary ID. */
internal class SpellingIndex(file: File, wordCount: Int) {
    private companion object { const val HEADER = 44 }

    private val data = file.inputStream().use {
        val size = it.channel.size()
        if (size !in HEADER.toLong()..16L * 1024 * 1024) throw IOException("Spelling index size")
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN)
    }
    private val records = data.getInt(4)
    private val payload: Int

    init {
        val bytes = data.getInt(8)
        if (data.getInt(0) != 0x31415753 || records !in 1..wordCount || bytes < 1 ||
            HEADER + 8L * records + bytes != data.capacity().toLong()) throw IOException("Spelling index header")
        payload = HEADER + 8 * records
        var priorId = -1
        var priorEnd = 0
        for (row in 0 until records) {
            val id = id(row)
            val end = end(row)
            if (id <= priorId || id >= wordCount || end <= priorEnd || end - priorEnd > 256 || end > bytes) {
                throw IOException("Spelling index record")
            }
            priorId = id
            priorEnd = end
        }
        if (priorEnd != bytes) throw IOException("Spelling index trailing bytes")
    }

    private fun id(row: Int) = data.getInt(HEADER + row * 8)
    private fun end(row: Int) = data.getInt(HEADER + row * 8 + 4)

    fun find(id: Int): String? {
        var low = 0
        var high = records
        while (low < high) {
            val mid = (low + high) ushr 1
            if (id(mid) < id) low = mid + 1 else high = mid
        }
        if (low == records || id(low) != id) return null
        val start = if (low == 0) 0 else end(low - 1)
        val bytes = ByteArray(end(low) - start)
        data.duplicate().apply { position(payload + start); get(bytes) }
        return String(bytes, Charsets.UTF_8)
    }
}
