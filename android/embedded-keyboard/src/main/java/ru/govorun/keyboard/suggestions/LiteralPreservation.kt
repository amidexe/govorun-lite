// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.ln1p

/** Retain short literal input if the proposed contextual correction is uncertain. */
internal class LiteralPreservation private constructor(
    private val dictionary: TypedLexicon,
    private val thresholds: DoubleArray,
    private val model: StandaloneConsensusForest,
) {
    fun preservesLiteral(
        raw: String,
        selected: String,
        history: List<String>,
        context: RussianWordContext,
        conversation: RussianWordContext,
        standalone: CenteredRuntime,
        expired: () -> Boolean,
        isolated: () -> String?,
    ): Boolean {
        if (raw.length !in 2..4 || selected == raw || selected.any { it !in 'а'..'я' } || expired()) return false
        val offset = (raw.length - 2) * 2
        if (thresholds[offset] == 0.0 && thresholds[offset + 1] == 0.0) return false
        val candidate = dictionary.contextId(selected) ?: return false
        val literal = dictionary.contextId(raw)
        val last = history.lastOrNull()?.let(dictionary::contextId)
        val before = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        fun counts(model: RussianWordContext, id: Int?): FloatArray {
            if (last == null || id == null) return FloatArray(2)
            return floatArrayOf(ln1p(model.count(last, id).toDouble()).toFloat(),
                if (before == null) 0f else ln1p(model.count(before, id, last).toDouble()).toFloat())
        }
        val candidateContext = counts(context, candidate) + counts(conversation, candidate)
        val threshold = thresholds[offset + if (candidateContext.any { it > 0f }) 1 else 0]
        if (threshold == 0.0 || expired()) return false
        val independent = isolated()?.let(TypedLexicon::key) ?: raw
        val scores = linkedMapOf<String, Pair<Float, Int>>()
        standalone.replacement(raw, null, literal != null, expired, contextScores = { word, score, edits ->
            scores[word] = score to edits
        })
        if (expired()) return false
        val original = scores[raw]?.first?.toDouble() ?: 0.0
        val option = scores[selected]
        val replacement = option?.first?.toDouble() ?: -30.0
        val rival = scores.entries.filter { it.key != raw && it.key != selected }.maxOfOrNull { it.value.first } ?: -30f
        val features = floatArrayOf(raw.length.toFloat(), (selected.length - raw.length).toFloat(),
            ln1p((literal?.let(dictionary::frequency) ?: 0).toDouble()).toFloat(),
            ln1p(dictionary.frequency(candidate).toDouble()).toFloat(),
            if (literal == null) 0f else 1f, if (last == null) 0f else 1f,
            if (independent == selected) 1f else 0f, if (independent == raw) 1f else 0f,
            original.toFloat(), (replacement - original).toFloat(), (replacement - rival).toFloat(),
            option?.second?.toFloat() ?: 4f)
        return model.probability(features + candidateContext + counts(context, literal) + counts(conversation, literal)) < threshold
    }

    companion object {
        fun load(stream: InputStream, dictionary: TypedLexicon): LiteralPreservation? = try {
            val data = DataInputStream(stream)
            if (data.readInt() != 0x4c505231) null else {
                val thresholds = DoubleArray(6) { data.readDouble() }
                val size = data.readInt()
                if (thresholds.any { it !in 0.0..1.0 } || size !in 1..32768 * 4) null else {
                    val bytes = ByteArray(size).also { data.readFully(it) }
                    val forest = StandaloneConsensusForest.read(ByteArrayInputStream(bytes))
                    if (forest.inputs == 20 && data.read() == -1) LiteralPreservation(dictionary, thresholds, forest)
                    else null
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
