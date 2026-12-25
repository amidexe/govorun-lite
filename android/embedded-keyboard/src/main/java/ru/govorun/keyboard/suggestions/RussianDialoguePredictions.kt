// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Ranked next words whose observed counts and smoothed probabilities support the context. */
internal class RussianDialoguePredictions(bytes: ByteArray, private val dictionary: TypedLexicon) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val rows: Int
    private val wordsStart: Int
    private val startOfSentence = dictionary.size + 1

    init {
        require(bytes.size in HEADER..12 * 1024 * 1024) { "Russian dialogue model size" }
        val version = data.getInt(0)
        require((version == RDP1 || version == RDP2) && bytes.copyOfRange(4, 36).contentEquals(dictionary.sha256())) {
            "Russian dialogue model vocabulary"
        }
        rows = data.getInt(36)
        val words = data.getInt(40)
        require(rows > 0 && words > 0 &&
            HEADER + (rows + 1L) * STRIDE + words * 3L == bytes.size.toLong()) { "Russian dialogue model layout" }
        wordsStart = HEADER + (rows + 1) * STRIDE
        require(offset(0) == 0 && offset(rows) == words) { "Russian dialogue model offsets" }
        var previous = 0L
        for (row in 0 until rows) {
            val key = rowKey(row)
            val conditioned = version == RDP2 && key and PREFIX_CONTEXT != 0L
            val history = if (conditioned) key xor PREFIX_CONTEXT else key
            val maxOptions = if (conditioned) 24 else 8
            require(key > previous && history and KEY_MASK == history &&
                (!conditioned || (history ushr ID_BITS in 1L..dictionary.size.toLong() &&
                    history and WORD_MASK in 1L..dictionary.size.toLong())) &&
                offset(row + 1) - offset(row) in 1..maxOptions) {
                "Russian dialogue model row"
            }
            previous = key
        }
        require(rowKey(rows) == 0L) { "Russian dialogue model end" }
        for (index in 0 until words) require(wordAt(index) < dictionary.size) { "Russian dialogue word ID" }
    }

    data class Continuations(val words: List<String>, val contextWords: Int)

    fun after(history: List<String>, sentenceOpening: Boolean, prefix: String = "") =
        continuations(history, sentenceOpening, prefix)?.words.orEmpty()

    fun continuations(history: List<String>, sentenceOpening: Boolean, prefix: String): Continuations? {
        if (history.isEmpty()) return null
        var key = 0L
        val start = (history.size - 3).coerceAtLeast(0)
        if (sentenceOpening && history.size <= 2) key = startOfSentence.toLong()
        for (index in start until history.size) {
            val id = dictionary.contextId(history[index])
            key = if (id == null) 0 else (key shl ID_BITS) or (id + 1).toLong()
        }
        while (key != 0L) {
            val row = find(key)
            if (row >= 0) {
                val startAt = offset(row)
                val endAt = offset(row + 1)
                val folded = TypedLexicon.key(prefix)
                val candidates = buildList {
                    for (index in startAt until endAt) {
                        val word = dictionary.word(wordAt(index))
                        if (word.length > prefix.length && TypedLexicon.key(word).startsWith(folded)) add(word)
                    }
                }
                var contextWords = 0
                var contextKey = key
                while (contextKey != 0L && contextKey != startOfSentence.toLong()) {
                    contextWords++
                    contextKey = contextKey ushr ID_BITS
                }
                return Continuations(candidates, contextWords)
            }
            // Remove the oldest word, or the sentence start marker.
            key = when {
                key ushr (2 * ID_BITS) != 0L -> key and (KEY_MASK ushr ID_BITS)
                key ushr ID_BITS != 0L -> key and (KEY_MASK ushr (2 * ID_BITS))
                else -> 0L
            }
            if (key == startOfSentence.toLong()) return null
        }
        return null
    }

    /** Exact two-word public context. A general preposition alone cannot promote a completion. */
    fun complete(history: List<String>, prefix: String): List<String> {
        if (history.size < 2 || prefix.length !in 2..32) return emptyList()
        val previous = history[history.lastIndex - 1]
        val first = dictionary.contextId(previous) ?: dictionary.restoredInfinitiveId(previous) ?: return emptyList()
        val second = dictionary.contextId(history.last()) ?: return emptyList()
        val row = find(PREFIX_CONTEXT or ((first + 1L) shl ID_BITS) or (second + 1L))
        if (row < 0) return emptyList()
        val folded = TypedLexicon.key(prefix)
        return buildList {
            for (index in offset(row) until offset(row + 1)) {
                val word = dictionary.word(wordAt(index))
                if (word.length > prefix.length && TypedLexicon.key(word).startsWith(folded)) add(word)
            }
        }
    }

    private fun find(key: Long): Int {
        var low = 0
        var high = rows
        while (low < high) {
            val mid = (low + high) ushr 1
            val value = rowKey(mid)
            if (value == key) return mid
            if (value < key) low = mid + 1 else high = mid
        }
        return -1
    }

    private fun rowKey(row: Int): Long = data.getLong(HEADER + row * STRIDE)
    private fun offset(row: Int): Int = data.getInt(HEADER + row * STRIDE + 8)
    private fun wordAt(index: Int): Int {
        val at = wordsStart + index * 3
        return (data.getShort(at).toInt() and 0xffff) or ((data.get(at + 2).toInt() and 0xff) shl 16)
    }

    private companion object {
        const val ID_BITS = 20
        const val RDP1 = 0x31504452
        const val RDP2 = 0x32504452
        const val PREFIX_CONTEXT = 1L shl 60
        const val WORD_MASK = (1L shl ID_BITS) - 1
        const val HEADER = 44
        const val STRIDE = 12
        const val KEY_MASK = (1L shl (3 * ID_BITS)) - 1
    }
}
