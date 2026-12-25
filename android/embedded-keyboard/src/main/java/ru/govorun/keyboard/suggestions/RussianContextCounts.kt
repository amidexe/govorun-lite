// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer

internal class RussianContextCounts(private val data: ByteBuffer, private val dictionary: TypedLexicon,
    readBlock: ((Int, ByteArray) -> Unit)? = null) {
    private val rows = data.getInt(40)
    private val entries = data.getInt(44)
    private val scale = data.getInt(64).toDouble()
    private val rowsStart = HEADER + dictionary.size * Short.SIZE_BYTES
    private val blocks: RussianContextBlocks?
    private val original: RussianContextBlock?

    init {
        require(data.getInt(36) == dictionary.size && rows > 0 && entries > 0 && scale > 0)
        val digest = ByteArray(32)
        data.duplicate().apply { position(4) }.get(digest)
        require(digest.contentEquals(dictionary.sha256()))
        if (data.getInt(0) == PACKED) {
            blocks = RussianContextBlocks(data, rowsStart, dictionary.size, readBlock)
            original = null
        } else {
            // Unblocked input for dictionary tools and cross-format verification.
            require(data.getInt(0) == MAGIC && readBlock == null)
            val boundary = rowsStart + (rows + 1L) * ROW_BYTES
            val low = boundary + entries.toLong() * Int.SIZE_BYTES
            val high = low + entries.toLong() * Short.SIZE_BYTES
            require(high + (entries + 3L) / 4 == data.capacity().toLong())
            blocks = null
            original = RussianContextBlock(
                LongArray(rows) { data.getLong(rowsStart + it * ROW_BYTES) },
                IntArray(rows + 1) { data.getInt(rowsStart + it * ROW_BYTES + 8) },
                IntArray(entries) { data.getInt(boundary.toInt() + 4 * it) },
                IntArray(entries) {
                    val upper = data.get(high.toInt() + (it ushr 2)).toInt() ushr ((it and 3) * 2)
                    ((upper and 3) shl 16) or (data.getShort(low.toInt() + 2 * it).toInt() and 0xffff)
                })
            require(original.starts[0] == 0 && original.starts[rows] == entries)
        }
    }

    fun unigram(id: Int) = data.getShort(HEADER + id * Short.SIZE_BYTES) / scale

    private fun RussianContextBlock.lowerBound(start: Int, end: Int, id: Int): Int {
        var low = start
        var high = end
        while (low < high) {
            val middle = (low + high) ushr 1
            if (entries[middle] and WORD_MASK < id) low = middle + 1 else high = middle
        }
        return low
    }

    private fun slice(key: Long, matching: IntRange): Evidence? {
        if (key == 0L) return null
        val block = original ?: blocks?.find(key) ?: return null
        val row = block.keys.binarySearch(key)
        if (row < 0) return null
        val start = block.starts[row]
        val end = block.starts[row + 1]
        val from = block.lowerBound(start, end, matching.first)
        val to = block.lowerBound(from, end, matching.last + 1)
        return if (to == from) null else Evidence(block, start, end, from, to)
    }

    internal inner class Evidence(private val block: RussianContextBlock, private val rowStart: Int,
        rowEnd: Int, val from: Int, val to: Int) {
        val total = block.totals[rowEnd - 1]
        val prefixTotal = block.totals[to - 1] - countBefore(from)
        private fun countBefore(index: Int) = if (index == rowStart) 0 else block.totals[index - 1]
        fun countAt(index: Int) = block.totals[index] - countBefore(index)
        fun word(index: Int) = block.entries[index] and WORD_MASK
        private fun find(id: Int) = block.lowerBound(from, to, id).takeIf { it < to && word(it) == id }

        fun count(id: Int) = find(id)?.let(::countAt) ?: 0

        fun score(id: Int, prefixWeight: Float, evidenceWeight: Float = 1f) = find(id)?.let { index ->
            evidenceWeight * (block.entries[index] ushr ID_BITS) / scale + prefixWeight * countAt(index) / prefixTotal
        } ?: 0.0

        fun writeFeatures(id: Int, features: FloatArray, offset: Int) {
            val index = find(id) ?: return
            features[offset] = ((block.entries[index] ushr ID_BITS) / scale).toFloat()
            features[offset + 1] = countAt(index).toFloat() / prefixTotal
        }

        fun mostFrequentIds(limit: Int = 3, minimumCount: Int = 1): IntArray {
            val ids = IntArray(limit) { -1 }
            val counts = IntArray(ids.size)
            for (index in from until to) {
                val count = countAt(index)
                if (count < minimumCount || count <= counts.last()) continue
                var place = counts.lastIndex
                while (place > 0 && count > counts[place - 1]) {
                    counts[place] = counts[place - 1]
                    ids[place] = ids[place - 1]
                    place--
                }
                counts[place] = count
                ids[place] = word(index)
            }
            return ids
        }
    }

    fun hasLongContext(history: List<String>, target: Int): Boolean {
        val sources = evidence(history, target..target, includeSkip = false)
        return sources[1] != null || sources[2] != null
    }

    fun hasSkipPair(previous: Int, target: Int) =
        slice(SKIP or (previous + 1L), target..target) != null

    fun hasPair(first: Int, second: Int): Boolean = slice(first + 1L, second..second) != null

    fun pairCount(first: Int, second: Int): Int = slice(first + 1L, second..second)?.prefixTotal ?: 0

    fun evidence(history: List<String>, matching: IntRange, includeSkip: Boolean): Array<Evidence?> {
        fun id(back: Int) = history.getOrNull(history.lastIndex - back)
            ?.let(dictionary::contextId)?.plus(1)?.toLong() ?: 0L
        val last = id(0)
        val previous = id(1)
        val third = id(2)
        val pair = if (last == 0L || previous == 0L) 0L else (previous shl ID_BITS) or last
        return arrayOf(slice(last, matching), slice(pair, matching),
            if (third == 0L || pair == 0L) null else slice((third shl (ID_BITS * 2)) or pair, matching),
            if (includeSkip && previous != 0L) slice(SKIP or previous, matching) else null)
    }

    companion object {
        private const val PACKED = 0x34524352
        private const val MAGIC = 0x33524352
        internal const val HEADER = 88
        private const val ID_BITS = 20
        private const val WORD_MASK = (1 shl ID_BITS) - 1
        private const val SKIP = 1L shl (3 * ID_BITS)
        private const val ROW_BYTES = 12
    }
}
