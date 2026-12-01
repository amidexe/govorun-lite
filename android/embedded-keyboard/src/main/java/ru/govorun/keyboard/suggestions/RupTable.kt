// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Shared access to legacy UTF-8 and compact Latin or Cyrillic vocabularies. */
internal class RupTable private constructor(buffer: ByteBuffer, private val allowHyphens: Boolean,
    bundledAlphabet: CharRange?) {
    constructor(bytes: ByteArray, allowHyphens: Boolean = false) :
        this(ByteBuffer.wrap(bytes), allowHyphens, null)

    // Only immutable RUP2 assets in the signed APK use this entry point. External bytes use full validation.
    constructor(buffer: java.nio.MappedByteBuffer, alphabet: CharRange) :
        this(buffer, alphabet.first == 'а', alphabet)

    private val data = buffer.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
    private val dense: Boolean
    private val denseRussian: Boolean
    private val denseHasHyphens: Boolean
    val size: Int
    private val packedLengths: ByteArray?
    private val offsetsAt: Int
    private val countsAt: Int
    private val overflowAt: Int
    private val overflowCount: Int
    private val payload: Int

    init {
        require(data.limit() in 20..16_777_216) { "Typing dictionary size" }
        val magic = data.getInt(0)
        val version = data.getInt(4)
        dense = magic == 0x32505552 && version == 2
        require(dense || (magic == 0x31505552 && version == 1)) { "Typing dictionary version" }
        if (dense) require(data.limit() >= 24) { "Typing dictionary header" }

        size = data.getInt(8)
        val length = data.getInt(12)
        val rowLimit = if (dense) 1_000_000 else 500_000
        require(size in 0..rowLimit && length >= 0) { "Typing dictionary layout" }
        overflowCount = if (dense) data.getInt(16) else 0
        require(overflowCount in 0..size) { "Typing dictionary frequency table" }
        offsetsAt = if (dense) 20 else 16
        countsAt = offsetsAt + 4 * (size + 1)
        overflowAt = countsAt + (if (dense) 2 else 4) * size
        payload = overflowAt + 8 * overflowCount
        require(payload.toLong() + length == data.limit().toLong()) { "Typing dictionary layout" }
        require(offset(0) == 0) { "Typing dictionary offset" }

        if (bundledAlphabet != null) {
            require(dense && size > 0 && offset(size) == length)
            packedLengths = null
            denseRussian = bundledAlphabet.first == 'а'
            denseHasHyphens = allowHyphens
        } else {
            val lengths = if (dense) ByteArray(size) else null
            packedLengths = lengths
            var start = 0
            var nextOverflow = 0
            val maxBytes = if (dense) 64 else 128
            for (id in 0 until size) {
                val end = offset(id + 1)
                val count = storedFrequency(id)
                require(end in (start + 1)..minOf(start + maxBytes, length) && count > 0) { "Typing dictionary entry" }
                if (lengths != null) lengths[id] = (end - start).toByte()
                start = end
                if (dense && count == COUNT_ESCAPE) {
                    require(nextOverflow < overflowCount && overflowId(nextOverflow) == id &&
                        overflowFrequency(nextOverflow) >= COUNT_ESCAPE) { "Typing dictionary frequency overflow" }
                    nextOverflow++
                }
            }
            require(start == length && nextOverflow == overflowCount) { "Typing dictionary trailing data" }
            val letters = DENSE_LETTERS
            var russian = true
            var hasHyphens = false
            if (dense) for (at in payload until data.limit()) {
                val letter = letters[data.get(at).toInt() and 255]
                require(letter != '\u0000' && (letter != '-' || allowHyphens)) { "Typing dictionary letter" }
                if (letter == '-') hasHyphens = true
                else if (letter.code < 128) russian = false
            }
            denseRussian = russian
            denseHasHyphens = hasHyphens
        }
    }

    private fun offset(id: Int) = data.getInt(offsetsAt + 4 * id)
    private fun storedFrequency(id: Int) = if (dense) data.getShort(countsAt + 2 * id).toInt() and 0xffff
        else data.getInt(countsAt + 4 * id)
    private fun overflowId(index: Int) = data.getInt(overflowAt + 8 * index)
    private fun overflowFrequency(index: Int) = data.getInt(overflowAt + 8 * index + 4)

    fun frequency(id: Int): Int {
        val count = storedFrequency(id)
        if (!dense || count != COUNT_ESCAPE) return count
        var low = 0
        var high = overflowCount
        while (low < high) {
            val mid = (low + high) ushr 1
            if (overflowId(mid) < id) low = mid + 1 else high = mid
        }
        return overflowFrequency(low)
    }

    private fun denseLetter(at: Int) = DENSE_LETTERS[data.get(at).toInt() and 255]

    /** Compare the normalized sort keys without materializing a word for each binary-search step. */
    fun compareKey(id: Int, key: String): Int {
        if (!dense) return TypedLexicon.key(word(id)).compareTo(key)
        val start = offset(id)
        val length = offset(id + 1) - start
        val at = payload + start
        for (i in 0 until minOf(length, key.length)) {
            val difference = DENSE_KEYS[data.get(at + i).toInt() and 255] - key[i]
            if (difference != 0) return difference
        }
        return length - key.length
    }

    fun word(id: Int): String {
        require(id in 0 until size)
        val start = payload + offset(id)
        val length = offset(id + 1) - offset(id)
        return if (dense) String(CharArray(length) { denseLetter(start + it) })
            else String(ByteArray(length) { data.get(start + it) }, Charsets.UTF_8)
    }

    fun characterCount(id: Int): Int {
        var at = payload + offset(id)
        val end = payload + offset(id + 1)
        if (dense) return end - at
        var count = 0
        while (at < end) {
            val first = data.get(at).toInt() and 255
            at += if (first < 128) 1 else if (first < 224) 2 else if (first < 240) 3 else 4
            count++
        }
        require(at == end) { "Typing dictionary UTF-8 boundary" }
        return count
    }

    fun decodeNormalized(id: Int, target: CharArray, normalization: CharArray) {
        var at = payload + offset(id)
        val end = payload + offset(id + 1)
        var count = 0
        if (dense) {
            while (at < end) target[count++] = normalization[denseLetter(at++).code]
            return
        }
        while (at < end) {
            val first = data.get(at++).toInt() and 255
            val code = when {
                first < 128 -> first
                first < 224 -> ((first and 31) shl 6) or (data.get(at++).toInt() and 63)
                first < 240 -> ((first and 15) shl 12) or ((data.get(at++).toInt() and 63) shl 6) or (data.get(at++).toInt() and 63)
                else -> { at += 3; 0xfffd }
            }
            target[count++] = normalization[code]
        }
    }

    fun russianLength(id: Int): Int {
        return packedLengths?.get(id)?.toInt() ?: if (dense) characterCount(id) else ((offset(id + 1) - offset(id)) / 2)
    }

    fun hyphenatedIds(): Sequence<Int> = sequence {
        if (!denseHasHyphens) return@sequence
        var word = 0
        var previous = -1
        for (at in payload until data.limit()) {
            if (data.get(at) != '-'.code.toByte()) continue
            while (payload + offset(word + 1) <= at) word++
            if (word != previous) yield(word)
            previous = word
        }
    }

    fun validateRussianWords() {
        if (dense) {
            require(denseRussian) { "Russian dictionary letter" }
            if (denseHasHyphens) for (id in hyphenatedIds()) {
                var afterLetter = false
                for (depth in 0 until russianLength(id)) {
                    val hyphen = russianLetter(id, depth) == '-'
                    require(!hyphen || afterLetter) { "Russian dictionary hyphen" }
                    afterLetter = !hyphen
                }
                require(afterLetter) { "Russian dictionary hyphen" }
            }
            return
        }
        for (id in 0 until size) {
            val length = offset(id + 1) - offset(id)
            require(length in 2..128 && length % 2 == 0) { "Russian dictionary word length" }
            for (i in 0 until length / 2) require(russianLetter(id, i) in 'а'..'я') { "Russian dictionary letter" }
        }
    }

    fun russianLetter(id: Int, depth: Int): Char {
        val start = payload + offset(id)
        if (dense) return DENSE_KEYS[data.get(start + depth).toInt() and 255]
        val at = start + 2 * depth
        val ch = (((data.get(at).toInt() and 31) shl 6) or (data.get(at + 1).toInt() and 63)).toChar()
        return when (ch) {
            'Ё', 'ё' -> 'е'
            in 'А'..'Я' -> ch + ('а' - 'А')
            else -> ch
        }
    }

    private val checksum by lazy { MessageDigest.getInstance("SHA-256").run { update(data.duplicate()); digest() } }
    fun sha256(): ByteArray = checksum.copyOf()

    private companion object {
        const val COUNT_ESCAPE = 65535
        val DENSE_LETTERS = CharArray(256) { code ->
            when (code) {
                in 0x41..0x5a, in 0x61..0x7a, 0x2d -> code.toChar()
                in 0xb0..0xef -> ('А'.code + code - 0xb0).toChar()
                0xa1 -> 'Ё'
                0xf1 -> 'ё'
                else -> '\u0000'
            }
        }
        val DENSE_KEYS = CharArray(DENSE_LETTERS.size) { code ->
            DENSE_LETTERS[code].lowercaseChar().let { if (it == 'ё') 'е' else it }
        }
    }
}
