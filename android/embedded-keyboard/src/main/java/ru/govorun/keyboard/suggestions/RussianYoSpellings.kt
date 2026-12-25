// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Exact morphological evidence. A valid independent spelling with е prevents automatic restoration. */
internal class RussianYoSpellings(private val lexicon: TypedLexicon, private val bytes: ByteArray) {
    init {
        require(bytes.size == HEADER + (lexicon.size + 7) / 8) { "Russian ё spelling index size" }
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(data.int == 0x314f5952 && data.int == lexicon.size &&
            bytes.copyOfRange(8, HEADER).contentEquals(lexicon.sha256())) { "Russian ё spelling index vocabulary" }
    }

    fun restore(surface: String): String? {
        if (surface.none { it == 'е' || it == 'Е' }) return null
        for (id in lexicon.prefixIds(surface)) {
            if (lexicon.characterCount(id) != surface.length) break
            if (bytes[HEADER + (id ushr 3)].toInt() and (1 shl (id and 7)) == 0) continue
            val word = lexicon.word(id)
            if (isYoAddition(surface, word)) return word
        }
        return null
    }

    fun keepsDictionarySpelling(dictionaryWord: String, learnedWord: String): Boolean {
        if (!differsOnlyByYo(dictionaryWord, learnedWord)) return false
        if (lexicon.id(dictionaryWord) == null || lexicon.id(learnedWord) == null) return false
        return restore(TypedLexicon.key(dictionaryWord)) == null
    }

    private companion object { const val HEADER = 40 }
}

internal fun RussianYoSpellings?.allowsAutomaticSpelling(original: String, replacement: String): Boolean =
    !differsOnlyByYo(original, replacement) || this?.restore(original).equals(replacement, ignoreCase = true)

private fun differsOnlyByYo(first: String, second: String): Boolean {
    if (first.length != second.length) return false
    var changed = false
    for (index in first.indices) {
        val a = first[index].lowercaseChar()
        val b = second[index].lowercaseChar()
        if (a == b) continue
        if (!(a == 'е' && b == 'ё' || a == 'ё' && b == 'е')) return false
        changed = true
    }
    return changed
}

private fun isYoAddition(surface: String, word: String): Boolean = !word.equals(surface, ignoreCase = true) &&
    surface.length == word.length && surface.indices.all { index ->
        val original = surface[index].lowercaseChar()
        val variant = word[index].lowercaseChar()
        original == variant || original == 'е' && variant == 'ё'
    }

/** Offers an independently selectable spelling for a full word, even if its readings are ambiguous. */
internal fun TypedLexicon.yoAlternative(surface: String, allowPlain: Boolean = false, allowed: (String) -> Boolean): String? {
    if (surface.none { it.lowercaseChar() in "её" }) return null
    var best: String? = null
    var bestCount = 0
    for (id in prefixIds(surface)) {
        if (characterCount(id) != surface.length) break
        val count = frequency(id)
        if (count <= bestCount) continue
        val word = word(id)
        if ((isYoAddition(surface, word) || allowPlain && isYoAddition(word, surface)) && allowed(word)) {
            best = word
            bestCount = count
        }
    }
    return best
}

internal fun List<String>.withYoAlternative(alternative: String?, prioritize: Boolean = true): List<String> = when {
    alternative == null -> this
    !prioritize -> if (any { it.equals(alternative, ignoreCase = true) }) this else this + alternative
    take(2).any { it.equals(alternative, ignoreCase = true) } -> this
    else -> take(1) + alternative + drop(1).filterNot { it.equals(alternative, ignoreCase = true) }
}
