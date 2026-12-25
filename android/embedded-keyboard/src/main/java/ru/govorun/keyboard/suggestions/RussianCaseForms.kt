// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.ANIMATE
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.CASE_MASK
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.HAS_ALTERNATES
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.MODIFIER
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.ONLY_PROPER
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.PERSON_NAME
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.PRIMARY_LEMMA
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.PROPER
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.SINGULAR
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Companion.WORD_MASK
import ru.govorun.keyboard.suggestions.RussianCaseCompletions.Completions
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.DATIVE
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.NOMINATIVE
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.governed

internal fun RussianCaseCompletions.singleModifierCase(word: String): Int {
    val id = dictionary.id(word) ?: return 0
    val cases = agreement(entry(id), MODIFIER) and CASE_MASK
    return if (caseIndex(cases) != null) cases else 0
}

private fun RussianCaseCompletions.nominalCases(id: Int): Int {
    val row = entry(id)
    if (row and WORD_MASK == 0 || agreement(row, MODIFIER) and CASE_MASK != 0 ||
        agreement(row, PRIMARY_LEMMA) and ONLY_PROPER != 0 || names?.isFiniteVerb(id) == true) return 0
    return agreement(row) and CASE_MASK
}

internal fun RussianCaseCompletions.completedNounCases(surface: String, previous: String): Int {
    val modifier = dictionary.id(previous) ?: return 0
    val noun = dictionary.id(surface) ?: return 0
    if (!modifierAgreesWithNoun(modifier, noun)) return 0
    return agreement(entry(modifier), MODIFIER) and CASE_MASK
}

internal fun RussianCaseCompletions.agreesAsNoun(word: String, required: Int): Boolean {
    val id = dictionary.id(word) ?: return false
    return agreesWithModifier(word, nominalCases(id), required)
}

internal fun RussianCaseCompletions.compatibleModifier(word: String, required: Int): Boolean {
    val id = dictionary.id(word) ?: return true
    val cases = nominalCases(id)
    return cases == 0 || agreesWithModifier(word, cases, required)
}

private fun RussianCaseCompletions.agreesWithModifier(word: String, cases: Int, required: Int): Boolean =
    cases and required != 0 || word.any { it.lowercaseChar() in "её" } &&
        dictionary.prefixIds(word).takeWhile { dictionary.characterCount(it) == word.length }
            .any { nominalCases(it) and required != 0 }

/** Reorder known nouns in their existing slots, preserving the literal and other parts of speech. */
internal fun RussianCaseCompletions.agreementOrder(words: List<String>, literal: String, required: Int): IntArray? {
    val slots = ArrayList<Int>()
    val matching = ArrayList<Int>()
    val rest = ArrayList<Int>()
    var changed = false
    for ((index, word) in words.withIndex()) {
        if (TypedLexicon.key(word) == literal) continue
        val id = dictionary.id(word) ?: continue
        val cases = nominalCases(id)
        if (cases == 0) continue
        val agrees = agreesWithModifier(word, cases, required)
        slots.add(index)
        if (agrees) {
            matching.add(index)
            if (rest.isNotEmpty()) changed = true
        } else rest.add(index)
    }
    if (!changed) return null
    val order = IntArray(words.size) { it }
    for ((index, candidate) in (matching + rest).withIndex()) order[slots[index]] = candidate
    return order
}

/** Keep incompatible nominal forms available below the visible three when the row has alternatives. */
internal fun RussianCaseCompletions.demoteModifierConflicts(
    words: List<String>, literal: String, required: Int,
): IntArray? {
    if (words.size <= 3) return null
    fun conflicts(index: Int): Boolean {
        val word = words[index]
        return TypedLexicon.key(word) != literal && !compatibleModifier(word, required)
    }
    val first = (0 until 3).firstOrNull(::conflicts) ?: return null
    val order = IntArray(words.size)
    val deferred = IntArray(words.size)
    var kept = 0
    var deferredCount = 0
    for (index in words.indices) {
        if (index == first || index > first && conflicts(index)) deferred[deferredCount++] = index
        else order[kept++] = index
    }
    if (kept < 3) return null
    deferred.copyInto(order, destinationOffset = kept, endIndex = deferredCount)
    return order
}

private fun RussianCaseCompletions.hasEveryCase(mask: Int): Boolean =
    (mask or (mask ushr 1) or (mask ushr 2) or (mask ushr 3)) and 0x111111 == 0x111111

private fun RussianCaseCompletions.nominativeRow(surface: String, properOnly: Boolean): Int? {
    val id = dictionary.id(surface) ?: return null
    val exact = entry(id)
    if (properOnly && agreement(exact, PRIMARY_LEMMA) and ONLY_PROPER == 0) return null
    val key = TypedLexicon.key(surface)
    fun isBase(row: Int): Boolean {
        val primary = agreement(row, PRIMARY_LEMMA)
        val family = (row and WORD_MASK) - 1
        return family >= 0 && (!properOnly || primary and ONLY_PROPER != 0) && primary and 15 != 0 &&
            TypedLexicon.key(dictionary.word(family)) == key
    }
    if (isBase(exact)) return exact
    if ('е' !in surface.lowercase()) return null
    // The folded index puts exact е/ё spellings together, before any longer completions.
    for (variant in dictionary.prefixIds(surface)) {
        if (dictionary.characterCount(variant) != surface.length) break
        val row = entry(variant)
        if (variant != id && isBase(row)) return row
    }
    return null
}

internal fun RussianCaseCompletions.governedForm(surface: String, history: List<String>, onCommit: Boolean): String? {
    val previous = history.lastOrNull()?.lowercase() ?: return null
    val row = nominativeRow(surface, properOnly = onCommit) ?: return null
    val wanted = expected(history) ?: return null
    val governed = governed(previous)
    val mask = when {
        wanted.animateCase != 0 -> {
            if (onCommit && !wanted.impliedSubject) return null
            caseFor(agreement(row, PRIMARY_LEMMA), wanted)
        }
        governed != 0 && !onCommit && Integer.bitCount(governed) > 4 -> wanted.preferred
        governed != 0 -> governed
        !onCommit -> caseFor(agreement(row, PRIMARY_LEMMA), wanted)
        else -> return null
    }
    if (mask == 0 || agreement(row, PRIMARY_LEMMA) and mask != 0) return null
    val form = inflection((row and WORD_MASK) - 1, mask) ?: return null
    return displayForm(form, agreement(row, PRIMARY_LEMMA))
}

private fun RussianCaseCompletions.displayForm(id: Int, flags: Int): String {
    val word = dictionary.word(id)
    return if (flags and ONLY_PROPER != 0) word.replaceFirstChar(Char::uppercase) else word
}

private fun RussianCaseCompletions.affinity(row: Int, mask: Int, learned: Set<Int>, exact: Int?): Int {
    if (agreement(row, PRIMARY_LEMMA) and mask == 0) return -1
    val family = row and WORD_MASK
    return when (family) {
        in learned -> 2
        exact -> 1
        else -> 0
    }
}

private fun RussianCaseCompletions.reading(id: Int, row: Int, mask: Int, learned: Set<Int>, exact: Int?): Int {
    if (agreement(row, PRIMARY_LEMMA) and HAS_ALTERNATES == 0) return row
    var best = row
    var support = affinity(row, mask, learned, exact)
    if (support == 2 || support >= 0 && learned.isEmpty() && exact == null) return row
    var low = firstAlternate(id)
    while (low < alternates) {
        val item = alternateAt(low++)
        if (item ushr 32 != id.toLong()) break
        val other = item.toInt()
        val score = affinity(other, mask, learned, exact)
        if (score > support) {
            best = other
            support = score
            if (support == 2) break
        }
    }
    return best
}

/** Rank dictionary forms that match the prefix and the case required by the context. */
internal fun RussianCaseCompletions.complete(history: List<String>, prefix: String, personal: List<String>, allowed: (String) -> Boolean,
    allowedName: (String) -> Boolean, cancelled: () -> Boolean): Completions {
    if (prefix.length !in 2..32 || history.isEmpty()) return Completions()
    val wanted = expected(history) ?: return Completions()
    if (wanted.allowed == 0) return Completions()
    val range = dictionary.prefixIds(prefix)
    if (range.isEmpty() || prefix.length == 2 && range.last - range.first >= 4096) return Completions()
    val families = personal.mapNotNull { dictionary.id(it) }.map { entry(it) and WORD_MASK }.toSet()
    val exact = dictionary.id(prefix)
    val exactFamily = exact?.let(::entry)?.let { row ->
        val family = row and WORD_MASK
        family.takeIf { it != 0 && agreement(row, PRIMARY_LEMMA) and NOMINATIVE != 0 &&
            !hasEveryCase(agreement(row)) && TypedLexicon.key(dictionary.word(it - 1)) == TypedLexicon.key(prefix) }
    }
    val best = IntArray(4) { -1 }
    val scores = LongArray(best.size) { -1 }
    val stem = TypedLexicon.key(prefix)
    val familyIds = IntArray(8) { -1 }
    val familyWeights = LongArray(familyIds.size)
    val previousId = history.lastOrNull()?.let(dictionary::contextId)
    val beforeId = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
    fun support(id: Int): Long = if (previousId == null) 0L else corpus?.correctionSupport(beforeId, previousId, id) ?: 0L
    val personCase = caseFor(ANIMATE, wanted) and SINGULAR
    val humanRecipient = wanted.animateCase == DATIVE
    val shortOrdinaryVerbPrefix = prefix.length == 2 && prefix.first().isLowerCase() &&
        wanted.animateCase != 0 && !wanted.contact
    val canSuggestName = caseIndex(personCase)?.let { it != 0 } == true &&
        !shortOrdinaryVerbPrefix &&
        (wanted.animateCase != 0 || governed(history.last().lowercase()) != 0)
    var givenName: String? = null
    var nameScore = -1L
    for (id in range) {
        if (id and 127 == 0 && cancelled()) return Completions()
        val row = entry(id)
        val cases = agreement(row)
        val familyId = (row and WORD_MASK) - 1
        val properName = agreement(row, PRIMARY_LEMMA) and (ONLY_PROPER or PERSON_NAME) ==
            (ONLY_PROPER or PERSON_NAME)
        if (canSuggestName && properName && cases and personCase != 0) {
            val nameReading = if (humanRecipient) reading(id, row, personCase, emptySet(), null) else row
            val flags = agreement(nameReading, PRIMARY_LEMMA)
            val nameFamily = (nameReading and WORD_MASK) - 1
            if (flags and PROPER != 0 && flags and personCase != 0 && nameFamily >= 0 &&
                (names?.givenNameMask(nameFamily) ?: 0) != 0 &&
                !hasEveryCase(cases) && dictionary.characterCount(id) > stem.length) {
                val count = commonNames[TypedLexicon.key(dictionary.word(nameFamily))] ?: 0
                if (count > 0 || humanRecipient && stem.length >= 3) {
                    val frequency = dictionary.frequency(id).toLong()
                    val score = 4 * frequency + dictionary.frequency(nameFamily) +
                        32 * support(id).coerceAtMost(10000) + 4L * count
                    if (score > nameScore) {
                        val word = dictionary.word(id).replaceFirstChar(Char::uppercase)
                        if (allowedName(word)) {
                            givenName = word
                            nameScore = score
                        }
                    }
                }
            }
        }
        if (stem.length >= 3 && familyId >= 0 && familyId !in familyIds &&
            (wanted.animateCase != 0 || agreement(row, PRIMARY_LEMMA) and PROPER != 0)) {
            val weight = dictionary.frequency(familyId).toLong() + (if (familyId + 1 in families) 1L shl 32 else 0)
            val start = if (agreement(entry(familyId), PRIMARY_LEMMA) and ANIMATE != 0) 0 else 4
            val end = start + 3
            val position = (start..end).firstOrNull { weight > familyWeights[it] }
            if (position != null) {
                for (j in end downTo position + 1) {
                    familyIds[j] = familyIds[j - 1]
                    familyWeights[j] = familyWeights[j - 1]
                }
                familyIds[position] = familyId
                familyWeights[position] = weight
            }
        }
        if (cases and wanted.allowed == 0) continue
        val analysis = reading(id, row, wanted.allowed, families, exactFamily)
        val family = analysis and WORD_MASK
        val primary = agreement(analysis, PRIMARY_LEMMA)
        val applicable = allowedFor(primary, wanted)
        if (cases and applicable == 0) continue
        val matchesFamily = family != 0 && primary and applicable != 0
        val frequency = dictionary.frequency(id).toLong()
        val lemmaFrequency = if (matchesFamily) dictionary.frequency(family - 1).toLong() else 0L
        // Surface frequency dominates, with bounded support for inflections of a common lemma.
        val lexical = 4 * frequency + minOf(lemmaFrequency, 16 * frequency + 64)
        val contextual = if (cases and wanted.preferred != 0) 4 * lexical else lexical
        val evidence = if (primary and PROPER != 0 && primary and wanted.allowed and SINGULAR != 0)
            2 * contextual else contextual
        val priority = when {
            matchesFamily && family in families -> 3L
            hasEveryCase(cases) -> 0L
            matchesFamily && family == exactFamily -> 2L
            else -> 1L
        }
        val score = (priority shl 40) + evidence
        val rank = scores.indexOfFirst { score > it }
        if (rank < 0 || !allowed(dictionary.word(id))) continue
        for (i in best.lastIndex downTo rank + 1) {
            best[i] = best[i - 1]
            scores[i] = scores[i - 1]
        }
        best[rank] = id
        scores[rank] = score
    }
    val alternatives = LinkedHashMap<String, Long>()
    var publicLead: String? = null
    var publicLeadScore = 0L
    for ((i, family) in familyIds.withIndex()) {
        if (family < 0) continue
        val flags = agreement(entry(family), PRIMARY_LEMMA)
        val mask = caseFor(flags, wanted)
        val form = inflection(family, mask) ?: continue
        val word = displayForm(form, flags)
        if (!allowed(word) || !TypedLexicon.key(word).startsWith(stem) &&
            !TypedLexicon.key(dictionary.word(family)).startsWith(stem)) continue
        if (wanted.animateCase == 0 && flags and PROPER == 0) continue
        val evidence = 2L * dictionary.frequency(form) + 32L * support(form).coerceAtMost(10000)
        // A human recipient is more likely than a place or thing after a bare dative verb.
        val multiplier = if (wanted.animateCase == DATIVE && wanted.objectCase == 0 && flags and ANIMATE != 0) {
            if (wanted.contact) 32 else 4
        } else 1
        val divisor = if (hasEveryCase(agreement(entry(form)))) 8 else 1
        val score = (familyWeights[i] + evidence) * multiplier / divisor
        if (score > (alternatives[word] ?: 0L)) alternatives[word] = score
        if (families.isNotEmpty()) {
            val publicScore = (dictionary.frequency(family) + evidence) * multiplier / divisor
            if (publicScore > publicLeadScore) {
                publicLead = word
                publicLeadScore = publicScore
            }
        }
    }
    val rankedForms = alternatives.entries.sortedByDescending { it.value }
    val familyLead = rankedForms.firstOrNull()?.key
    val familyScore = rankedForms.firstOrNull()?.value ?: 0L
    if (best[0] < 0) return Completions(rankedForms.take(4).map { it.key }, givenName)
    val first = best[0]
    val firstFlags = agreement(entry(first), PRIMARY_LEMMA)
    val surfaceScore = dictionary.frequency(first) + 32L * support(first).coerceAtMost(10000)
    val preferFamily = familyLead != null && (wanted.animateCase != 0 || firstFlags and PROPER == 0) &&
        familyScore >= surfaceScore
    val leader = reading(best[0], entry(best[0]), wanted.allowed, families, exactFamily)
    val primary = agreement(leader, PRIMARY_LEMMA)
    val lemma = (leader and WORD_MASK).takeIf {
        it > 0 && primary and PROPER != 0 && primary and wanted.allowed != 0
    }?.let { dictionary.word(it - 1) }?.takeIf {
        TypedLexicon.key(it).startsWith(TypedLexicon.key(prefix)) && allowed(it)
    }
    // A learned family may win this prefix. Keep the ordinary form it displaced selectable.
    val secondReading = publicLead?.takeIf { preferFamily && it != familyLead && exactFamily !in families }
        ?: rankedForms.getOrNull(1)?.takeIf {
            preferFamily && wanted.contact && it.value * 4 >= familyScore
        }?.key
    val words = (listOfNotNull(familyLead.takeIf { preferFamily }, secondReading, dictionary.word(best[0]), lemma,
        familyLead) + best.drop(1).filter { it >= 0 }.map(dictionary::word))
        .distinctBy(TypedLexicon::key).take(best.size)
    return Completions(words, givenName)
}
