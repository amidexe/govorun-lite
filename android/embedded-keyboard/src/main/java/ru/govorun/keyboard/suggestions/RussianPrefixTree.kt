// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A small frozen tree ensemble. Scores are used only for pairwise ordering. */
internal class RussianPrefixTree private constructor(
    private val roots: IntArray,
    private val features: IntArray,
    private val left: IntArray,
    private val right: IntArray,
    private val values: DoubleArray,
    private val movable: Int,
    val margin: Float,
    val inputCount: Int,
) {
    fun canReplace(index: Int) = movable and (1 shl index) != 0

    fun score(inputs: FloatArray): Double {
        var result = 0.0
        for (root in roots) {
            var node = root
            while (features[node] >= 0) {
                node = if (inputs[features[node]] <= values[node]) left[node] else right[node]
            }
            result += values[node]
        }
        return result
    }

    companion object {
        private const val MAGIC = 0x31545052
        private const val HEADER = 24
        private const val NODE_BYTES = 20
        fun load(assets: AssetManager, fileName: String, inputCount: Int): RussianPrefixTree? = try {
            assets.open("keyboard/$fileName").use { stream ->
                val data = ByteBuffer.wrap(stream.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                require(data.remaining() >= HEADER && data.int == MAGIC && data.int == inputCount)
                val treeCount = data.int
                val nodeCount = data.int
                val movable = data.int
                val margin = data.float
                require(treeCount in 1..96 && nodeCount in treeCount..1600 &&
                    movable in 1..7 && margin.isFinite() && margin >= 0f &&
                    data.remaining() == treeCount * Int.SIZE_BYTES + nodeCount * NODE_BYTES)
                val roots = IntArray(treeCount) { data.int }
                require(roots.first() == 0 && roots.last() < nodeCount &&
                    (1 until roots.size).all { roots[it] > roots[it - 1] })
                val features = IntArray(nodeCount)
                val left = IntArray(nodeCount)
                val right = IntArray(nodeCount)
                val values = DoubleArray(nodeCount)
                for (tree in roots.indices) {
                    val end = roots.getOrElse(tree + 1) { nodeCount }
                    for (node in roots[tree] until end) {
                        features[node] = data.int
                        left[node] = data.int
                        right[node] = data.int
                        values[node] = data.double
                        require(values[node].isFinite() && (features[node] == -1 ||
                            features[node] in 0 until inputCount &&
                            left[node] in node + 1 until end && right[node] in node + 1 until end))
                    }
                }
                RussianPrefixTree(roots, features, left, right, values, movable, margin, inputCount)
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
