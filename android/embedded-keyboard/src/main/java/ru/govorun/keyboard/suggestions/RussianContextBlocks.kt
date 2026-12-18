// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** A block contains whole histories. Entry indices are local to the block. */
internal class RussianContextBlock(
    val keys: LongArray, val starts: IntArray, val entries: IntArray, val totals: IntArray,
) {
    val bytes get() = keys.size * 8 + starts.size * 4 + entries.size * 8
}

/** RCR4 uses a small sorted directory followed by independent deflate streams.
 * The reader only faults the directory into the IME. No extracted copy is needed.
 */
internal class RussianContextBlocks(
    private val data: ByteBuffer, start: Int, private val vocabulary: Int,
    private val read: ((Int, ByteArray) -> Unit)?,
) {
    private val count = data.getInt(start)
    private val directory = start + 4
    private val payload = directory + count * RECORD
    private val cache = LinkedHashMap<Int, RussianContextBlock>(16, .75f, true)
    private var bytes = 0

    init {
        require(count in 1..100_000 && payload < data.capacity())
        require(offset(0) == payload)
        var rows = 0L
        var entries = 0L
        for (i in 0 until count) {
            val at = directory + i * RECORD
            require(key(i) > (if (i == 0) 0L else key(i - 1)))
            require(offset(i) >= payload && offset(i + 1) - offset(i) in 1..MAX_SIZE)
            require(data.getInt(at + 12) in 1..MAX_SIZE)
            require(data.getInt(at + 16) in 1..256 && data.getInt(at + 20) in 1..65536)
            rows += data.getInt(at + 16)
            entries += data.getInt(at + 20)
        }
        require(rows == data.getInt(40).toLong() && entries == data.getInt(44).toLong())
    }

    private fun key(block: Int) = data.getLong(directory + block * RECORD)
    private fun offset(block: Int) = if (block == count) data.capacity()
        else payload + data.getInt(directory + block * RECORD + 8)

    fun find(key: Long): RussianContextBlock? {
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (key(mid) > key) high = mid else low = mid + 1
        }
        if (low == 0) return null
        val index = low - 1
        synchronized(cache) { cache[index]?.let { return it } }
        // Never hold the cache lock across an APK read, including on the correction path.
        val block = try {
            decode(index)
        } catch (_: IOException) {
            return null
        } catch (_: DataFormatException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        synchronized(cache) {
            cache[index]?.let { return it }
            cache[index] = block
            bytes += block.bytes
            val oldest = cache.values.iterator()
            while (bytes > CACHE_BYTES && oldest.hasNext()) {
                bytes -= oldest.next().bytes
                oldest.remove()
            }
        }
        return block
    }

    private fun decode(index: Int): RussianContextBlock {
        val at = directory + index * RECORD
        val compressed = ByteArray(offset(index + 1) - offset(index))
        if (read != null) read(offset(index), compressed)
        else data.duplicate().apply { position(offset(index)) }.get(compressed)
        val raw = ByteArray(data.getInt(at + 12))
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            require(inflater.inflate(raw) == raw.size && inflater.finished() && inflater.remaining == 0)
        } finally {
            inflater.end()
        }
        val rows = data.getInt(at + 16)
        val size = data.getInt(at + 20)
        val scores = raw.size - size * 2
        val result = RussianContextBlock(LongArray(rows), IntArray(rows + 1), IntArray(size), IntArray(size))
        var pos = 0
        fun next(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                require(pos < scores && shift <= 56)
                val byte = raw[pos++].toInt()
                value = value or ((byte and 127).toLong() shl shift)
                if (byte >= 0) return value
                shift += 7
            }
        }
        var history = key(index)
        var entry = 0
        for (row in 0 until rows) {
            val token = next()
            val delta = token ushr 1
            require(if (row == 0) delta == 0L else delta > 0L && delta <= Long.MAX_VALUE - history)
            history += delta
            result.keys[row] = history
            val length = if (token and 1L == 0L) 1L else next()
            require(length in 1L..(size - entry).toLong())
            var word = 0
            var sum = 0
            repeat(length.toInt()) {
                val item = next()
                require((item ushr 1) < vocabulary - word)
                word += (item ushr 1).toInt()
                val count = if (item and 1L == 0L) 1L else next()
                require(count in 1L..65535L)
                sum += count.toInt()
                val value = scores + 2 * entry
                val score = (raw[value].toInt() and 255) or (raw[value + 1].toInt() shl 8)
                require(sum <= 262143 && score in 0..4095)
                result.entries[entry] = (score shl 20) or word
                result.totals[entry++] = sum
                word++
            }
            result.starts[row + 1] = entry
        }
        require(pos == scores && entry == size && (index + 1 == this.count || history < key(index + 1)))
        return result
    }

    companion object {
        private const val RECORD = 24
        private const val CACHE_BYTES = 512 * 1024
        private const val MAX_SIZE = 512 * 1024
    }
}

// A map of the APK header is cheap. Read random payload blocks separately so
// a long conversation cannot gradually fault in the entire language table.
internal fun readContextBlock(assets: AssetManager, name: String, offset: Int, target: ByteArray) {
    assets.openFd(name).use { asset ->
        try {
            var n = 0
            while (n < target.size) {
                val bytes = android.system.Os.pread(asset.fileDescriptor, target, n, target.size - n,
                    asset.startOffset + offset + n)
                if (bytes <= 0) throw IOException("Unexpected end of language table")
                n += bytes
            }
        } catch (error: android.system.ErrnoException) {
            throw IOException(error)
        }
    }
}
