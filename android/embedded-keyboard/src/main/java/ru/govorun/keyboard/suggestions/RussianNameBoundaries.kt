// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

/** Split a given name from a nominative patronymic or an agreeing indicative verb. */
internal class RussianNameBoundaries(
    private val dictionary: TypedLexicon,
    private val grammar: RussianBoundaryGrammar,
    private val search: RupPrefixSearch,
    private val plausibleOneKeyEdit: (String, String) -> Boolean,
) {
    private data class Candidate(val cut: Int, val patronymic: Boolean)

    fun find(
        surface: String,
        cases: RussianCaseCompletions,
        yo: RussianYoSpellings?,
        expired: () -> Boolean,
        unlisted: (String) -> Boolean,
    ): String? {
        if (surface.length !in 7..24 || expired()) return null
        val raw = TypedLexicon.key(surface)
        if (raw.any { it !in 'а'..'я' } || dictionary.contextId(raw) != null) return null
        val markedCut = (1 until surface.length).firstOrNull { surface[it].isUpperCase() }
        if (markedCut != null && (markedCut + 1 until surface.length).any { surface[it].isUpperCase() }) return null
        val cuts = if (markedCut == null) 3..raw.length - 3 else markedCut..markedCut
        var candidate: Candidate? = null
        for (cut in cuts) {
            if (expired()) return null
            if (cut < 3 || raw.length - cut < 3) continue
            val name = dictionary.contextId(raw.substring(0, cut)) ?: continue
            val genders = grammar.givenNameMask(name)
            if (genders == 0 || !cases.isUnambiguousGivenName(name) || dictionary.frequency(name) < 12) continue
            val tail = raw.substring(cut)
            val second = dictionary.contextId(tail) ?: continue
            if (!dictionary.predictions.allows(tail)) continue
            val patronymic = genders and grammar.patronymicMask(second) != 0 && dictionary.frequency(second) >= 3
            val verb = markedCut == null && genders and grammar.verbMask(second) != 0 && dictionary.frequency(second) >= 30 &&
                dictionary.word(second).all(Char::isLowerCase)
            if (!patronymic && !verb) continue
            if (candidate != null) return null
            candidate = Candidate(cut, patronymic)
        }
        val (cut, patronymic) = candidate ?: return null
        if (!unlisted(raw) || expired()) return null
        val competing = search.find(raw, 1, 16, 8_000, expired)
        if (!competing.complete || expired() || competing.hits.any {
                it.count >= 3 && plausibleOneKeyEdit(raw, TypedLexicon.key(dictionary.word(it.id)))
            }) return null
        val name = surface.substring(0, cut).replaceFirstChar(Char::uppercase)
        val tail = surface.substring(cut)
        val spelling = yo?.restore(tail) ?: tail
        return name + " " + if (patronymic) spelling.replaceFirstChar(Char::uppercase) else spelling
    }
}
