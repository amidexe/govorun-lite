// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.ln1p

/** Protect the literal when the accepted word boundary has weak evidence. */
internal class BoundaryAbstention private constructor(
    private val cutoffs: DoubleArray,
    private val bias: Double,
    private val weights: DoubleArray,
) {
    fun filter(
        raw: String,
        selected: String?,
        dictionary: TypedLexicon,
        context: RussianWordContext,
        dialog: RussianWordContext?,
        standalone: CenteredRuntime,
        rescue: StandaloneConsensusRescue?,
        expired: () -> Boolean,
    ): String? {
        if (selected == null || ' ' !in selected || expired()) return selected
        val vector = features(raw, TypedLexicon.key(selected), dictionary, context, dialog, standalone, rescue, expired)
            ?: return selected
        if (expired()) return selected
        var score = bias
        for (i in weights.indices) score += weights[i] * vector[i]
        val cutoff = cutoffs[vector[5].toInt()]
        return selected.takeIf { score >= cutoff }
    }

    companion object {
        private const val MAGIC = 0x42415331
        private const val LENGTH = 26

        fun load(stream: InputStream): BoundaryAbstention? = try {
            val input = DataInputStream(stream)
            if (input.readInt() != MAGIC || input.readInt() != LENGTH) null else {
                val values = DoubleArray(LENGTH + 3) { input.readDouble() }
                if (input.read() != -1 || values.any { !it.isFinite() }) null else {
                    BoundaryAbstention(values.copyOfRange(0, 2), values[2], values.copyOfRange(3, values.size))
                }
            }
        } catch (_: IOException) {
            null
        }

        fun features(
            raw: String,
            selected: String,
            dictionary: TypedLexicon,
            context: RussianWordContext,
            dialog: RussianWordContext?,
            standalone: CenteredRuntime,
            rescue: StandaloneConsensusRescue?,
            expired: () -> Boolean,
        ): DoubleArray? {
            if (raw.length !in 4..14 || '-' in selected) return null
            val words = selected.split(' ')
            if (words.size !in 2..3) return null
            fun count(id: Int?) = if (id == null) 0 else dictionary.frequency(id)
            fun pair(model: RussianWordContext?, first: Int?, second: Int?) =
                if (first == null || second == null) 0 else model?.count(first, second) ?: 0
            fun triple(model: RussianWordContext?, first: Int?, second: Int?, third: Int?) =
                if (first == null || second == null || third == null) 0 else model?.count(first, third, second) ?: 0
            fun frequency(n: Int) = ln1p(n.toDouble())
            val collapsed = words.joinToString("")
            val options = words.map(dictionary::contextId)
            val first = options[0]
            val second = options[1]
            val third = options.getOrNull(2)
            val pair1 = pair(context, first, second)
            val existing = dictionary.contextId(raw)
            var competition = DoubleArray(6)
            val single = standalone.replacement(raw, null, existing != null, expired, rescue = rescue,
                trace = { competition = it })
            val signal = doubleArrayOf(
                raw.length.toDouble(), words.size.toDouble(), words.minOf { it.length }.toDouble(), words[0].length.toDouble(),
                (collapsed.length - raw.length).toDouble(), if (collapsed == raw) 1.0 else 0.0, frequency(count(existing)),
                frequency(count(dictionary.contextId(collapsed))), frequency(options.minOf { count(it) }), frequency(count(first)),
                frequency(count(second)), frequency(count(third)), frequency(pair1), frequency(pair(context, second, third)),
                frequency(pair(dialog, first, second)), frequency(pair(dialog, second, third)),
                frequency(triple(context, first, second, third)), frequency(triple(dialog, first, second, third)),
                frequency(pair1) - frequency(second?.let(context::precedingCount) ?: 0),
                if (single == null || TypedLexicon.key(single) == raw) 0.0 else 1.0,
            )
            return signal + competition
        }
    }
}
