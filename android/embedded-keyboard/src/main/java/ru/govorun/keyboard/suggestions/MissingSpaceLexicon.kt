// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** An offline exact lookup, generated from corpus bigram counts and lexical protections. */
internal class MissingSpaceLexicon(lexicon: String) {
    data class Candidate(val text: String, val competingWordLimit: Double)

    private val rows = buildMap {
        for (line in lexicon.lineSequence()) {
            if (line.isEmpty()) continue
            val tab = line.indexOf('\t')
            val end = line.lastIndexOf('\t')
            require(tab in 4..14 && end > tab)
            val key = line.substring(0, tab)
            val text = line.substring(tab + 1, end)
            require(text.count { it == ' ' } == 1 && text.replace(" ", "") == key)
            val limit = line.substring(end + 1).toDouble()
            require(limit.isFinite())
            require(put(key, Candidate(text, limit)) == null)
        }
    }

    private val oneLetterWords = rows.values.mapNotNull { candidate ->
        candidate.text.first().takeIf { candidate.text[1] == ' ' }
    }.toSet()

    fun candidate(raw: String): Candidate? = rows[raw]
    fun supportsInitial(letter: Char): Boolean = letter in oneLetterWords

    companion object {
        private const val MAX_BYTES = 512 * 1024

        fun load(input: InputStream): MissingSpaceLexicon? {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return load(bytes.toByteArray())
                if (count > MAX_BYTES - bytes.size()) return null
                bytes.write(buffer, 0, count)
            }
        }

        fun load(bytes: ByteArray): MissingSpaceLexicon? =
            if (bytes.size > MAX_BYTES) null
            else try {
                MissingSpaceLexicon(bytes.toString(Charsets.UTF_8))
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}
