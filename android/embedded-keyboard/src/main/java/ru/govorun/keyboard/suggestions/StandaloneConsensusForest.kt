// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.exp

internal class StandaloneConsensusForest private constructor(
    val inputs: Int,
    private val initial: Double,
    private val trees: Array<Array<Node>>,
) {
    private data class Node(val feature: Int, val value: Double, val left: Int, val right: Int, val missingLeft: Boolean)

    fun probability(features: FloatArray): Double {
        require(features.size == inputs)
        var score = initial
        for (tree in trees) {
            var cursor = 0
            while (true) {
                val n = tree[cursor]
                if (n.feature < 0) {
                    score += n.value
                    break
                }
                val value = features[n.feature].toDouble()
                val left = if (value.isNaN()) n.missingLeft else value <= n.value
                cursor = if (left) n.left else n.right
            }
        }
        return 1.0 / (1.0 + exp(-score))
    }

    companion object {
        fun read(stream: InputStream): StandaloneConsensusForest = DataInputStream(BufferedInputStream(stream)).use { input ->
            val inputs = input.readInt().also { n -> require(n in 1..256) }
            val count = input.readInt().also { n -> require(n in 1..512) }
            val initial = input.readDouble().also { value -> require(value.isFinite()) }
            val trees = Array(count) {
                val size = input.readInt().also { n -> require(n in 1..255) }
                Array(size) { index ->
                    val node = Node(input.readInt(), input.readDouble(), input.readInt(), input.readInt(), input.readBoolean())
                    require(node.value.isFinite() && node.feature in -1 until inputs)
                    require(node.feature < 0 || node.left in index + 1 until size && node.right in index + 1 until size)
                    node
                }
            }
            require(input.read() == -1)
            StandaloneConsensusForest(inputs, initial, trees)
        }
    }
}
