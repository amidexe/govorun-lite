package com.govorun.lite.keyboard

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer


internal class RussianMaskTokenizer(data: ByteArray) {
    private val byteTokens: IntArray
    private val mergePairs: LongArray
    private val mergeRanks: IntArray
    private val mergeResults: IntArray
    private val added: Map<String, Int>
    private val addedPattern: Regex
    val cls: Int
    val sep: Int
    val mask: Int
    val pad: Int

    private val recent = object : LinkedHashMap<String, IntArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?) = size > 768
    }

    init {
        val input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        check(input.int == 0x31424d52) // RMB1
        val vocabularySize = input.int
        val count = input.int
        val specialCount = input.int
        check(vocabularySize > 0 && specialCount > 0)
        byteTokens = IntArray(256) { input.int }
        check(count in 1..input.remaining() / 16)
        mergePairs = LongArray(count)
        mergeRanks = IntArray(count)
        mergeResults = IntArray(count)
        for (i in 0 until count) {
            mergePairs[i] = input.long
            mergeRanks[i] = input.int
            mergeResults[i] = input.int
        }
        check(specialCount <= input.remaining() / 8)
        added = buildMap(specialCount) {
            repeat(specialCount) {
                val length = input.int
                val id = input.int
                check(length in 1..input.remaining() && id >= 0)
                val token = ByteArray(length)
                input.get(token)
                put(token.toString(Charsets.UTF_8), id)
            }
        }
        check(!input.hasRemaining() && added.size == specialCount)
        addedPattern = Regex(added.keys.sortedByDescending(String::length).joinToString("|") {
            if (it == "[MASK]") "\\s*" + Regex.escape(it) else Regex.escape(it)
        })
        cls = added.getValue("[CLS]")
        sep = added.getValue("[SEP]")
        mask = added.getValue("[MASK]")
        pad = added.getValue("<|padding|>")
    }

    fun encode(text: String): IntArray {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val tokens = ArrayList<Int>()
        var start = 0
        for (special in addedPattern.findAll(normalized)) {
            encodeText(normalized.substring(start, special.range.first), tokens)
            tokens.add(added.getValue(if (special.value.endsWith("[MASK]")) "[MASK]" else special.value))
            start = special.range.last + 1
        }
        encodeText(normalized.substring(start), tokens)
        return tokens.toIntArray()
    }

    private fun encodeText(text: String, output: MutableList<Int>) {
        for (piece in pieces.findAll(text)) {
            val ids = recent.getOrPut(piece.value) { merge(piece.value) }
            for (id in ids) output.add(id)
        }
    }

    private fun merge(text: String): IntArray {
        val bytes = text.encodeToByteArray()
        val ids = IntArray(bytes.size) { byteTokens[bytes[it].toInt() and 255] }
        var size = ids.size
        while (size > 1) {
            var best = -1
            var bestRank = Int.MAX_VALUE
            var result = 0
            for (i in 0 until size - 1) {
                val key = (ids[i].toLong() shl 32) or ids[i + 1].toLong()
                val pair = mergePairs.binarySearch(key)
                if (pair >= 0 && mergeRanks[pair] < bestRank) {
                    best = i
                    bestRank = mergeRanks[pair]
                    result = mergeResults[pair]
                }
            }
            if (best < 0) break
            ids[best] = result
            ids.copyInto(ids, best + 1, best + 2, size)
            size--
        }
        return if (size == ids.size) ids else ids.copyOf(size)
    }

    companion object {
        private val pieces = Regex("'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+")
    }
}
