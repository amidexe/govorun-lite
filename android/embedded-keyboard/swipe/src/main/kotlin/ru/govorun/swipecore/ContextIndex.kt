// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale

/** Read-only GRC1 context scores indexed by the exact Android dictionary IDs. */
internal class ContextIndex(path: File, words: File, wordCount: Int) {
    private companion object {
        const val HEADER_BYTES = 52
        const val RECORD_BYTES = 5
    }
    private val data = path.inputStream().use {
        val size = it.channel.size()
        if (size !in (HEADER_BYTES + 8L)..32L * 1024 * 1024) throw IOException("Context index size")
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN)
    }
    private val rows = data.getInt(8)
    private val rowOffsets: Int
    private val keys: Int
    private val pairs: Int

    init {
        if (data.getInt(0) != 0x31435247 || data.getInt(4) != wordCount) throw IOException("Context index header")
        val pairCount = data.getInt(12)
        val keyBytes = data.getInt(16)
        val keysStart = HEADER_BYTES + 8L * (rows + 1L)
        if (rows < 1 || pairCount < rows || keyBytes < rows ||
            keysStart + keyBytes + RECORD_BYTES.toLong() * pairCount != data.capacity().toLong()) throw IOException("Context index counts")
        val hash = ByteArray(32)
        data.duplicate().apply { position(20); get(hash) }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(words.inputStream(), digest).use {
            val buffer = ByteArray(65536)
            while (it.read(buffer) != -1) { /* Consume the entire dictionary. */ }
        }
        if (!hash.contentEquals(digest.digest())) throw IOException("Context dictionary mismatch")
        rowOffsets = HEADER_BYTES + 4 * (rows + 1)
        keys = keysStart.toInt()
        pairs = keys + keyBytes
        if (keyOffset(0) != 0 || pairOffset(0) != 0 || keyOffset(rows) != keyBytes || pairOffset(rows) != pairCount) {
            throw IOException("Context index endpoints")
        }
        for (row in 0 until rows) {
            val start = keyOffset(row)
            val end = keyOffset(row + 1)
            val first = pairOffset(row)
            val last = pairOffset(row + 1)
            if (start < 0 || end <= start || end > keyBytes || first < 0 || last <= first || last > pairCount) {
                throw IOException("Context index row")
            }
            if (row > 0 && compareKeys(keyOffset(row - 1), start, start, end) >= 0) throw IOException("Context key order")
            var previousId = -1
            for (pair in first until last) {
                val id = wordId(pair)
                if (id <= previousId || id >= wordCount || boostByte(pair) !in 1..254) throw IOException("Context pair order or value")
                previousId = id
            }
        }
    }

    private fun keyOffset(row: Int) = data.getInt(HEADER_BYTES + 4 * row)
    private fun pairOffset(row: Int) = data.getInt(rowOffsets + 4 * row)
    private fun wordId(pair: Int) = data.getInt(pairs + RECORD_BYTES * pair)
    private fun boostByte(pair: Int) = data.get(pairs + RECORD_BYTES * pair + 4).toInt() and 255
    private fun keyByte(offset: Int) = data.get(keys + offset).toInt() and 255

    private fun compareKeys(first: Int, firstEnd: Int, second: Int, secondEnd: Int): Int {
        for (i in 0 until minOf(firstEnd - first, secondEnd - second)) {
            val diff = keyByte(first + i) - keyByte(second + i)
            if (diff != 0) return diff
        }
        return (firstEnd - first) - (secondEnd - second)
    }

    private fun compareKey(row: Int, key: ByteArray): Int {
        val start = keyOffset(row)
        val size = keyOffset(row + 1) - start
        for (i in 0 until minOf(size, key.size)) {
            val diff = keyByte(start + i) - (key[i].toInt() and 255)
            if (diff != 0) return diff
        }
        return size - key.size
    }

    fun row(previousWord: String?): Int {
        if (previousWord.isNullOrEmpty()) return -1
        val key = previousWord.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)
        var low = 0
        var high = rows
        while (low < high) {
            val mid = (low + high) ushr 1
            if (compareKey(mid, key) < 0) low = mid + 1 else high = mid
        }
        return if (low < rows && compareKey(low, key) == 0) low else -1
    }

    fun boost(row: Int, id: Int): Double {
        if (row < 0) return 0.0
        var low = pairOffset(row)
        val end = pairOffset(row + 1)
        var high = end
        while (low < high) {
            val mid = (low + high) ushr 1
            if (wordId(mid) < id) low = mid + 1 else high = mid
        }
        return if (low == end || wordId(low) != id) 0.0 else boostByte(low) / 127.0
    }
}
