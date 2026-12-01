// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale

/** Folded lexicographic index; surfaces stay in the mapped file until requested. */
class WordIndex @Throws(IOException::class) constructor(path: File) : AutoCloseable {
    private val file = RandomAccessFile(path, "r")
    private var data: ByteBuffer?
    private val count: Int
    private val payload: Int
    private val compactCyrillic: Boolean

    init {
        try {
            val size = file.length()
            if (size !in 20L..256L * 1024 * 1024) throw IOException("Word index size")
            val buffer = file.channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN)
            val magic = buffer.getInt(0)
            val version = buffer.getInt(4)
            compactCyrillic = magic == 0x32535753 && version == 2
            if (!compactCyrillic && (magic != 0x31535753 || version != 1)) throw IOException("Word index header")
            count = buffer.getInt(8)
            val bytes = buffer.getInt(12)
            if (count !in 1..5_000_000 || bytes < 1 || 16L + 4L * (count + 1) + bytes != size) throw IOException("Word index counts")
            var previous = buffer.getInt(16)
            if (previous != 0) throw IOException("Word index offsets")
            for (id in 1..count) {
                val next = buffer.getInt(16 + 4 * id)
                if (next <= previous || next - previous > 256 || next > bytes) throw IOException("Word index entry")
                previous = next
            }
            if (previous != bytes) throw IOException("Word index trailing data")
            payload = 16 + 4 * (count + 1)
            data = buffer
        } catch (error: Throwable) {
            file.close()
            throw error
        }
    }

    fun size() = count

    fun word(id: Int): String {
        val buffer = checkNotNull(data) { "Word index closed" }
        require(id in 0 until count) { "Word ID outside index" }
        val start = buffer.getInt(16 + 4 * id)
        val length = buffer.getInt(20 + 4 * id) - start
        if (compactCyrillic) {
            return String(CharArray(length) { i ->
                when (val code = buffer.get(payload + start + i).toInt() and 255) {
                    in 0xb0..0xef -> 'А' + (code - 0xb0)
                    0xa1 -> 'Ё'
                    0xf1 -> 'ё'
                    else -> error("Invalid compact swipe spelling")
                }
            })
        }
        val bytes = ByteArray(length)
        buffer.duplicate().apply { position(payload + start); get(bytes) }
        return String(bytes, Charsets.UTF_8)
    }

    private fun lowerBound(key: String): Int {
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (fold(word(mid)) < key) low = mid + 1 else high = mid
        }
        return low
    }

    fun find(word: String): Int {
        val key = fold(word)
        val index = lowerBound(key)
        return if (index < count && fold(word(index)) == key) index else -1
    }

    fun complete(prefix: String, limit: Int): List<String> {
        val key = fold(prefix)
        if (key.length < 2 || limit < 1) return emptyList()
        val result = ArrayList<String>()
        for (id in lowerBound(key) until count) {
            val surface = word(id)
            if (!fold(surface).startsWith(key)) break
            result.add(surface)
            if (result.size == limit) break
        }
        return result
    }

    fun prefixRange(prefix: String): IntArray {
        val key = fold(prefix)
        return intArrayOf(lowerBound(key), lowerBound(key + '\uffff'))
    }

    @Throws(IOException::class)
    override fun close() {
        data = null
        file.close()
    }

    companion object {
        @JvmStatic fun fold(word: String) = word.lowercase(Locale.ROOT).replace('ё', 'е').replace('ъ', 'ь')
    }
}
