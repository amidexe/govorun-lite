// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import ru.govorun.keyboard.BackspaceEditing

/** Sorted references to canonical dictionary spellings with one interior letter omitted. */
internal class InitialOmissions(private val bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes)
    private val count: Int
    private val words: Int

    init {
        require(bytes.size >= 8 && data.int == 0x4f4d4931) { "Initial omissions header" }
        count = data.int
        require(count in 0..(bytes.size - 8) / 4) { "Initial omissions size" }
        words = 8 + 4 * count
    }

    fun replacement(input: BackspaceEditing.TypedEvidence): String? {
        val word = input.word
        if (word.length !in 4..9 || input.taps.size != word.length) return null
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            val reference = data.getInt(8 + 4 * mid)
            val start = words + (reference ushr 4)
            val skip = reference and 15
            if (start !in words until bytes.size) return null
            val length = bytes[start].toInt()
            if (length !in 5..10 || skip !in 1 until length - 1 || length >= bytes.size - start) return null
            var order = 0
            for (i in 0 until minOf(length - 1, word.length)) {
                val letter = bytes[start + 1 + i + (if (i >= skip) 1 else 0)]
                order = ('а' + letter.toInt()) - word[i].lowercaseChar()
                if (order != 0) break
            }
            if (order == 0) order = length - 1 - word.length
            when {
                order < 0 -> low = mid + 1
                order > 0 -> high = mid
                else -> {
                    if (!word.indices.all { i -> input.taps[i].any { it.letter.lowercaseChar() == word[i].lowercaseChar() && it.distanceSquared <= .25f } }) return null
                    return String(CharArray(length) { 'а' + bytes[start + 1 + it].toInt() })
                }
            }
        }
        return null
    }
}
