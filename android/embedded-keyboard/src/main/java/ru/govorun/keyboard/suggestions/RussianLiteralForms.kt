// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** OpenCorpora forms. Short literal spellings have an exact bit index, including rare in-vocabulary forms. */
internal class RussianLiteralForms(private val bytes: ByteArray, dictionary: TypedLexicon) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val extended: Boolean
    private val hasFragments: Boolean
    private val markedCount: Int

    init {
        require(bytes.size >= HEADER) { "Russian literal forms header" }
        val version = data.int
        hasFragments = version == 0x35464c52
        extended = hasFragments || version == 0x34464c52
        markedCount = if (version == 0x33464c52 || extended) {
            require(bytes.size >= MARKED_START) { "Russian marked forms header" }
            data.getInt(MARKED_START - 4).also { require(it in 0..(32 * 32 + SHORT_BYTES * 8)) }
        } else 0
        val size = when (version) {
            0x31464c52 -> HEADER + BYTE_COUNT
            0x32464c52 -> HEADER + BYTE_COUNT + SHORT_BYTES
            0x33464c52 -> MARKED_START + 4 * markedCount
            0x34464c52 -> MARKED_START + 4 * markedCount + TWO_BYTES
            0x35464c52 -> MARKED_START + 4 * markedCount + TWO_BYTES + FRAGMENT_BYTES
            else -> throw IllegalArgumentException("Russian literal forms version")
        }
        require(bytes.size == size && data.int == BYTE_COUNT && data.int == PROBES) {
            "Russian literal forms version"
        }
        val binding = ByteArray(32).also { data.get(it) }
        require(binding.contentEquals(dictionary.sha256())) { "Russian literal forms vocabulary" }
    }

    fun protectsShort(raw: String): Boolean {
        // The earlier asset has no complete short-form evidence, so abstain on this path.
        if (raw.length == 2 && extended) {
            val index = shortIndex(raw) ?: return true
            return bytes[MARKED_START + 4 * markedCount + (index ushr 3)].toInt() and (1 shl (index and 7)) != 0
        }
        if (bytes.size == HEADER + BYTE_COUNT || raw.length !in 3..4) return true
        val bit = (shortIndex(raw) ?: return true) - 32 * 32
        return bytes[HEADER + BYTE_COUNT + (bit ushr 3)].toInt() and (1 shl (bit and 7)) != 0
    }

    /** Every recorded analysis is a proper noun or an abbreviation. Mixed common spellings stay protected. */
    fun isCaseMarked(raw: String): Boolean = markedEntry(raw) >= 0

    /** A case-only spelling with no established inflection in the public word-frequency corpus. */
    fun hasRareFamily(raw: String): Boolean = extended && markedEntry(raw).let { it >= 0 && it and 1 != 0 }

    fun hasOnlyObliqueReadings(raw: String): Boolean = extended && markedEntry(raw).let { it >= 0 && it and 2 != 0 }

    private fun markedEntry(raw: String): Int {
        if (markedCount == 0 || raw.length !in 2..4) return -1
        val index = shortIndex(raw) ?: return -1
        var low = 0
        var high = markedCount
        while (low < high) {
            val mid = (low + high) ushr 1
            val record = data.getInt(MARKED_START + 4 * mid)
            val candidate = if (extended) record ushr 2 else record
            if (candidate == index) return record
            if (candidate < index) low = mid + 1 else high = mid
        }
        return -1
    }

    private fun shortIndex(raw: String): Int? {
        var code = 0
        for (letter in raw) {
            if (letter !in 'а'..'я') return null
            code = code * 32 + (letter - 'а')
        }
        return code + when (raw.length) {
            2 -> 0
            3 -> 32 * 32
            else -> 32 * 32 + (1 shl 15)
        }
    }

    fun protects(raw: String, verifyFragments: Boolean = false): Boolean {
        if (raw.length !in 4..14 || raw.any { it !in 'а'..'я' }) return false
        var hash = 0xcbf29ce484222325UL.toLong()
        for (letter in raw) {
            hash = (hash xor letter.code.toLong()) * 0x100000001b3L
        }
        hash = (hash xor (hash ushr 33)) * 0xff51afd7ed558ccdUL.toLong()
        hash = hash xor (hash ushr 33)
        var bit = hash.toInt() and MASK
        val step = (hash ushr 32).toInt() or 1
        repeat(PROBES) {
            val value = bytes[HEADER + (bit ushr 3)].toInt()
            if (value and (1 shl (bit and 7)) == 0) return false
            bit = (bit + step) and MASK
        }
        if (verifyFragments && hasFragments) {
            // A positive Bloom lookup can be a collision. Every real form contains only recorded fragments.
            var fragment = 0
            for ((i, ch) in raw.withIndex()) {
                fragment = ((fragment shl 5) or (ch - 'а')) and ((1 shl 20) - 1)
                if (i >= 3 && bytes[bytes.size - FRAGMENT_BYTES + (fragment ushr 3)].toInt() and
                    (1 shl (fragment and 7)) == 0) return false
            }
        }
        return true
    }

    private companion object {
        const val HEADER = 44
        const val BYTE_COUNT = 1 shl 22
        const val FRAGMENT_BYTES = (1 shl 20) / 8
        const val TWO_BYTES = 32 * 32 / 8
        const val SHORT_BYTES = ((1 shl 15) + (1 shl 20)) / 8
        const val MARKED_START = HEADER + BYTE_COUNT + SHORT_BYTES + 4
        const val MASK = BYTE_COUNT * 8 - 1
        const val PROBES = 8
    }
}
