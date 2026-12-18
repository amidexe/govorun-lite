// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object RussianCaseGovernment {
    const val NOMINATIVE = 15
    const val GENITIVE = 15 shl 4
    const val DATIVE = 15 shl 8
    const val ACCUSATIVE = 15 shl 12
    const val INSTRUMENTAL = 15 shl 16
    const val PREPOSITIONAL = 15 shl 20

    private val objectPronouns = arrayOf(
        arrayOf("он", "она", "оно", "они"), arrayOf("его", "её", "его", "их"),
        arrayOf("ему", "ей", "ему", "им"), arrayOf("его", "её", "его", "их"),
        arrayOf("им", "ей", "им", "ими"), arrayOf("нём", "ней", "нём", "них"),
    )
    private val obliquePersonalPronouns = objectPronouns.drop(1).flatMap { it.asList() }.toSet()

    fun isObliquePersonalPronoun(word: String) = word in obliquePersonalPronouns

    fun objectPronoun(case: Int, genders: Int): String? {
        var pronoun: String? = null
        for (gender in 0..3) if (genders and (1 shl gender) != 0) {
            val form = objectPronouns[case][gender]
            if (pronoun != null && pronoun != form) return null
            pronoun = form
        }
        return pronoun
    }

    // Four bits at each case position represent masculine, feminine, neuter and plural.
    fun governed(word: String?) = when (word) {
        "это" -> NOMINATIVE
        "нет" -> GENITIVE
        "к", "ко", "благодаря", "вопреки", "согласно", "навстречу" -> DATIVE
        "без", "безо", "близ", "вдоль", "вместо", "вне", "внутри", "возле", "вокруг", "для",
        "до", "из", "изо", "кроме", "мимо", "напротив", "насчёт", "насчет", "около", "от", "ото",
        "после", "против", "ради", "среди", "у" -> GENITIVE
        "перед", "передо", "над" -> INSTRUMENTAL
        "при" -> PREPOSITIONAL
        "про", "сквозь", "через" -> ACCUSATIVE
        "в", "во", "на", "о", "об", "обо" -> ACCUSATIVE or PREPOSITIONAL
        "с", "со" -> INSTRUMENTAL or GENITIVE or ACCUSATIVE
        "за", "под", "подо" -> ACCUSATIVE or INSTRUMENTAL
        "между" -> INSTRUMENTAL or GENITIVE
        "по" -> DATIVE or PREPOSITIONAL or ACCUSATIVE
        else -> 0
    }

    fun prepositionCase(word: String) = if (word == "это" || word == "нет") 0 else governed(word)

    fun locationCase(word: String) = when (word) {
        "в", "во", "на" -> PREPOSITIONAL
        "за", "над", "перед", "под", "подо", "между" -> INSTRUMENTAL
        "возле", "около", "у" -> GENITIVE
        else -> 0
    }
}

/** Agreement masks for ordinary words and proper names, bound to the same vocabulary. */
internal class RussianBoundaryGrammar(private val bytes: ByteArray, dictionary: TypedLexicon) {
    private val adverbs = HEADER + dictionary.size
    private val interjections = adverbs + (dictionary.size + 7) / 8
    private val names = interjections + (dictionary.size + 7) / 8
    private val speakers = names + dictionary.size
    private val hasExtendedGrammar: Boolean

    init {
        require(bytes.size >= names)
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        hasExtendedGrammar = when (data.int) {
            0x32474252 -> false // RBG2
            0x33474252 -> true  // RBG3
            else -> throw IllegalArgumentException("Russian boundary grammar format")
        }
        require(bytes.size == if (hasExtendedGrammar) speakers + dictionary.size else names)
        require(data.int == dictionary.size)
        val binding = ByteArray(32).also { data.get(it) }
        require(binding.contentEquals(dictionary.sha256()))
    }

    fun isSubject(id: Int) = subjectMask(id) != 0
    fun isAdverb(id: Int) = bytes[adverbs + id / 8].toInt() and (1 shl (id % 8)) != 0
    fun isInterjection(id: Int) = bytes[interjections + id / 8].toInt() and (1 shl (id % 8)) != 0
    fun subjectAgreesWithVerb(first: Int, second: Int) =
        subjectMask(first) and verbMask(second) != 0
    fun givenNameMask(id: Int) = nameAndVerbFlags(id) and 7
    fun patronymicMask(id: Int) = (nameAndVerbFlags(id) ushr 4) and 7
    fun isImperative(id: Int) = nameAndVerbFlags(id) and 128 != 0
    fun verbMask(id: Int) = (bytes[HEADER + id].toInt() and 255) ushr 4
    fun isFiniteVerb(id: Int) = verbMask(id) != 0 || isImperative(id) ||
        hasExtendedGrammar && bytes[speakers + id].toInt() and 0xf0 != 0
    internal fun isSpeakerPronoun(id: Int) = speakerMask(id) != 0
    fun speakerAgreesWithVerb(first: Int, second: Int) = hasExtendedGrammar &&
        speakerMask(first) and ((bytes[speakers + second].toInt() and 255) ushr 4) != 0

    internal fun subjectMask(id: Int) = bytes[HEADER + id].toInt() and 15
    private fun speakerMask(id: Int) = if (hasExtendedGrammar) bytes[speakers + id].toInt() and 15 else 0
    private fun nameAndVerbFlags(id: Int) = if (hasExtendedGrammar) bytes[names + id].toInt() and 255 else 0

    private companion object {
        const val HEADER = 40
    }
}
