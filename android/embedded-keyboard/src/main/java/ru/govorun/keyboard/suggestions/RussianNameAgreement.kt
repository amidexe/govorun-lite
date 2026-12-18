// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.CASE_MASK
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.HAS_ALTERNATES
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.MODIFIER
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.ONLY_PROPER
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.PERSON_NAME
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.PRIMARY_LEMMA
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.PROPER
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.WORD_MASK
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.NOMINATIVE

internal fun RussianCaseCompletions.givenNameAgreement(surface: String, history: List<String>): List<RussianNameForms.NameAgreement> {
    if (surface.length < 4) return emptyList()
    val grammar = names ?: return emptyList()
    val name = history.lastOrNull() ?: return emptyList()
    val id = dictionary.id(name) ?: dictionary.contextId(name) ?: return emptyList()
    val row = entry(id)
    val primary = agreement(row, PRIMARY_LEMMA)
    val dedicatedName = primary and (ONLY_PROPER or PERSON_NAME) == (ONLY_PROPER or PERSON_NAME)
    if (!dedicatedName && !name.first().isUpperCase()) return emptyList()
    val minimumPrefix = when {
        !dedicatedName -> 6
        primary and NOMINATIVE != 0 && !surface.first().isUpperCase() -> 5
        else -> 4
    }
    if (surface.length < minimumPrefix) return emptyList()
    val expectation = expected(history.dropLast(1))
    if (!dedicatedName && (expectation == null || grammar.isFiniteVerb(id) ||
            agreement(row, MODIFIER) and CASE_MASK != 0)) {
        return emptyList()
    }
    val readings = ArrayList<RussianNameForms.NameAgreement>()
    val governedReadings = ArrayList<RussianNameForms.NameAgreement>()
    fun addReading(candidate: Int) {
        val flags = agreement(candidate, PRIMARY_LEMMA)
        val family = (candidate and WORD_MASK) - 1
        if (family < 0 || flags and PROPER == 0) return
        // Alternate analyses record a proper noun. The lemma carries the given-name tag.
        val genders = grammar.givenNameMask(family)
        if (genders and 3 == 0) return
        val lemma = TypedLexicon.key(dictionary.word(family))
        val frequency = dictionary.frequency(family) + 4L * (commonNames[lemma] ?: 0)
        val wanted = expectation?.let { caseFor(flags, it) } ?: 0
        for (gender in 1..2) {
            if (genders and gender == 0) continue
            val possibleCases = flags and (gender * 0x111111)
            if (possibleCases == 0) continue
            val reading = RussianNameForms.NameAgreement(gender, possibleCases, frequency)
            readings.add(reading)
            val governed = possibleCases and wanted
            if (governed != 0) governedReadings.add(reading.copy(cases = governed))
        }
    }
    fun addReadings(spelling: Int) {
        val spellingRow = entry(spelling)
        addReading(spellingRow)
        if (agreement(spellingRow, PRIMARY_LEMMA) and HAS_ALTERNATES != 0) {
            var next = firstAlternate(spelling)
            while (next < alternates) {
                val item = alternateAt(next++)
                if (item ushr 32 != spelling.toLong()) break
                addReading(item.toInt())
            }
        }
    }
    addReadings(id)
    // A written е can stand for ё in a given name. Keep the editor text intact.
    dictionary.yoAlternative(name) { variant ->
        dictionary.id(variant)?.let(::entry)?.let { agreement(it, PRIMARY_LEMMA) and PROPER != 0 } == true
    }?.let(dictionary::id)?.takeUnless { it == id }?.let(::addReadings)
    return governedReadings.ifEmpty { readings }
}
