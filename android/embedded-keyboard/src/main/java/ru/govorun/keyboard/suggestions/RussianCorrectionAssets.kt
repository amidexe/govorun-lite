// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer

import java.io.IOException
import java.io.InputStream

/** The correction ranker and its optional feature tables all bind to the same typed vocabulary. */
@JvmOverloads
internal fun loadRussianCorrectionModel(dictionary: TypedLexicon, context: RussianWordContext,
    conversation: RussianWordContext?, literalForms: RussianLiteralForms? = null,
    prepositions: RussianPrepositionBoundaries? = null,
    boundaryGrammar: RussianBoundaryGrammar? = null,
    standalone: ByteBuffer? = null,
    open: (String) -> InputStream): RussianCorrectionRanker {
    fun <T> optional(name: String, load: (InputStream) -> T?): T? = try { open(name).use(load) }
        catch (_: IOException) { null }
        catch (_: IllegalArgumentException) { null }
    return RussianCorrectionRanker(dictionary, context, open("correction.rur").use { it.readBytes() }, conversation,
        optional("context-correction.scr") { it.readBytes() },
        if (standalone != null) dictionary.standaloneCorrection(standalone) else
            optional("standalone-correction.cws") { dictionary.standaloneCorrection(ByteBuffer.wrap(it.readBytes())) },
        optional("missing-space.tsv", MissingSpaceLexicon::load),
        optional("standalone-consensus.bin", StandaloneConsensusRescue::load),
        optional("boundary-abstention.bin", BoundaryAbstention::load),
        optional("short-context-fallback.bin") { ShortContextFallback.load(it, dictionary) },
        optional("contextual-repeat.bin") { ContextualRepeatCorrection.load(it, dictionary) },
        optional("literal-preservation.bin") { LiteralPreservation.load(it, dictionary) },
        literalForms ?: optional("literal-forms.bin") { RussianLiteralForms(it.readBytes(), dictionary) },
        optional("place-spellings.tsv", RussianPlaceSpellings::load),
        prepositions ?: optional("preposition-pairs.tsv") { RussianPrepositionBoundaries(it, dictionary) },
        boundaryGrammar ?: optional("boundary-grammar.bin") { RussianBoundaryGrammar(it.readBytes(), dictionary) },
        optional("short-usage.bin") { RussianShortUsage(it.readBytes()) })
}

/** Immutable word evidence and observed editing rules in the frozen ranker asset. */
internal class RussianCorrectionTables(
    private val data: ByteBuffer, private val header: Int,
    private val outsideStart: Int, private val outsideCount: Int,
    private val ruleStart: Int, private val ruleCount: Int,
) {
    fun evidence(word: String, id: Int): Int {
        if (id >= 0) return data.get(header + id).toInt()
        var hash = 0xcbf29ce484222325UL.toLong()
        for (letter in word) hash = (hash xor letter.code.toLong()) * 0x100000001b3L
        val key = hash and 0x1fffffffffffffffL
        var low = 0
        var high = outsideCount
        while (low < high) {
            val mid = (low + high) ushr 1
            val entry = data.getLong(outsideStart + mid * 8)
            val other = entry ushr 2
            when {
                other == key -> return (entry and 3).toInt()
                other < key -> low = mid + 1
                else -> high = mid
            }
        }
        return 0
    }

    private fun span(word: String, start: Int, end: Int): Long {
        var number = 0L
        for (i in start until end) number = number * 33 + (word[i] - 'а' + 1)
        return number
    }

    fun errorCount(word: String, raw: String, start: Int, wordEnd: Int, rawEnd: Int, position: Int): Float {
        val key = (span(word, start, wordEnd) shl 18) or (span(raw, start, rawEnd) shl 2) or position.toLong()
        var low = 0
        var high = ruleCount
        while (low < high) {
            val mid = (low + high) ushr 1
            val at = ruleStart + mid * 12
            val other = data.getLong(at)
            when {
                other == key -> return data.getFloat(at + 8)
                other < key -> low = mid + 1
                else -> high = mid
            }
        }
        return 0f
    }
}
