// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

class BeamDecoder(path: String) : AutoCloseable {
    private var handle = create(path)

    @Synchronized
    fun run(emissions: FloatArray?, scoring: DoubleArray?, pruning: DoubleArray?): DoubleArray {
        check(handle != 0L) { "Decoder is closed" }
        require(emissions != null && scoring?.size == 3 && pruning?.size == 2) { "Decoder input dimensions" }
        return decode(handle, emissions, scoring[0], scoring[1], scoring[2], pruning[0], pruning[1])
    }

    /** Keys have already been folded by PersonalWords. A missing letter cannot be a word boundary. */
    @Synchronized
    internal fun wordIds(keys: List<String>, alphabet: String): IntArray {
        check(handle != 0L) { "Decoder is closed" }
        if (keys.isEmpty()) return IntArray(0)
        val labels = IntArray(keys.sumOf { it.length + 1 })
        var offset = 0
        for (key in keys) {
            for (letter in key) {
                val id = alphabet.indexOf(letter)
                labels[offset++] = if (id >= 0) id else -2
            }
            labels[offset++] = -1
        }
        return findWordIds(handle, labels)
    }

    @Synchronized
    fun wordFrequencies(ids: IntArray?): DoubleArray {
        check(handle != 0L) { "Decoder is closed" }
        requireNotNull(ids) { "Null word IDs" }
        return frequencies(handle, ids)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            destroy(handle)
            handle = 0
        }
    }

    private companion object {
        init {
            System.loadLibrary("govorunbeam")
        }

        @JvmStatic private external fun create(path: String): Long
        @JvmStatic private external fun destroy(handle: Long)
        @JvmStatic private external fun decode(
            handle: Long, emissions: FloatArray, gamma: Double, beta: Double,
            frequency: Double, pruneGamma: Double, pruneBeta: Double,
        ): DoubleArray
        @JvmStatic private external fun findWordIds(handle: Long, keys: IntArray): IntArray
        @JvmStatic private external fun frequencies(handle: Long, ids: IntArray): DoubleArray
    }
}
