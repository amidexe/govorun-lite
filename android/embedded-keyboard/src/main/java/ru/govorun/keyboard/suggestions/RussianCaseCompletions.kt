// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Case and agreement metadata attached to the IDs of the bundled typing lexicon. */
internal class RussianCaseCompletions(bytes: ByteArray, private val dictionary: TypedLexicon,
    private val corpus: RussianWordContext? = null) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val rowsAt: Int
    private val hintsAt: Int
    private val hints: Int
    private val alternatesAt: Int
    private val formsAt: Int
    private val formCount: Int
    private val alternates: Int

    init {
        require(bytes.size >= HEADER && data.getInt(0) == 0x34464352 && data.getInt(4) == dictionary.size)
        val patterns = data.getInt(8)
        hints = data.getInt(12)
        alternates = data.getInt(16)
        formCount = data.getInt(20)
        require(patterns in 1..4096 && hints >= 0 && alternates >= 0 &&
            bytes.size.toLong() == HEADER + PATTERN_BYTES.toLong() * patterns + 4L * dictionary.size + 8L * hints + 8L * alternates + 8L * formCount)
        require(bytes.copyOfRange(24, HEADER).contentEquals(dictionary.sha256()))
        rowsAt = HEADER + PATTERN_BYTES * patterns
        hintsAt = rowsAt + 4 * dictionary.size
        alternatesAt = hintsAt + 8 * hints
        formsAt = alternatesAt + 8 * alternates
        for (id in 0 until dictionary.size) {
            val row = entry(id)
            require(row ushr WORD_BITS < patterns && row and WORD_MASK <= dictionary.size)
        }
        var previous = -1L
        for (index in 0 until hints) {
            val hint = data.getLong(hintsAt + 8 * index)
            require(hint ushr 3 > previous && hint and 7L in 1..5)
            previous = hint ushr 3
        }
        var previousWord = 0
        for (index in 0 until alternates) {
            val item = data.getLong(alternatesAt + 8 * index)
            val id = (item ushr 32).toInt()
            require(id in previousWord until dictionary.size && item.toInt() ushr WORD_BITS < patterns &&
                item.toInt() and WORD_MASK in 1..dictionary.size)
            previousWord = id
        }
        var previousForm = -1L
        for (i in 0 until formCount) {
            val item = data.getLong(formsAt + 8 * i)
            val key = item ushr WORD_BITS
            require(key > previousForm && key ushr 5 < dictionary.size && key and 31 < 24 &&
                item.toInt() and WORD_MASK < dictionary.size)
            previousForm = key
        }
    }

    private fun entry(id: Int) = data.getInt(rowsAt + 4 * id)
    private fun agreement(row: Int, offset: Int = ALL_FORMS) =
        data.getInt(HEADER + PATTERN_BYTES * (row ushr WORD_BITS) + offset)

    // Four bits at each case position represent masculine, feminine, neuter and plural.
    private fun governed(word: String?) = when (word) {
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

    private fun hint(prep: Int, head: Int): Int {
        val key = (prep.toLong() shl WORD_BITS) or head.toLong()
        var low = 0
        var high = hints
        while (low < high) {
            val mid = (low + high) ushr 1
            val value = data.getLong(hintsAt + 8 * mid)
            val found = value ushr 3
            if (found == key) return 15 shl (4 * (value.toInt() and 7))
            if (found < key) low = mid + 1 else high = mid
        }
        return 0
    }

    private data class Expectation(val allowed: Int, val preferred: Int = 0, val animateCase: Int = 0,
        val objectCase: Int = 0, val impliedSubject: Boolean = false, val contact: Boolean = false)

    private fun caseIndex(mask: Int): Int? {
        if (mask == 0) return null
        val index = Integer.numberOfTrailingZeros(mask) / 4
        return index.takeIf { mask and (15 shl (4 * index)).inv() == 0 }
    }

    private fun government(history: List<String>, prepAt: Int, allowed: Int): Expectation {
        if (allowed == 0 || caseIndex(allowed) != null) return Expectation(allowed)
        val term = history[prepAt].lowercase()
        if (term in TOPIC && allowed and PREPOSITIONAL != 0)
            return Expectation(allowed, allowed and PREPOSITIONAL)
        if (term in WITH && history.getOrNull(prepAt - 1)?.lowercase() in COMPANION &&
            allowed and INSTRUMENTAL != 0) return Expectation(allowed and INSTRUMENTAL)
        val prep = dictionary.contextId(history[prepAt]) ?: return Expectation(allowed)
        val head = history.getOrNull(prepAt - 1)?.let(dictionary::contextId)
        val local = head?.let { hint(prep, it + 1) and allowed } ?: 0
        return Expectation(allowed, if (local != 0) local else hint(prep, 0) and allowed)
    }

    private fun expected(history: List<String>): Expectation? {
        val last = history.lastOrNull()?.lowercase() ?: return null
        val direct = governed(last)
        if (direct != 0) return government(history, history.lastIndex, direct)
        val id = dictionary.id(last) ?: return null
        val flags = agreement(entry(id), MODIFIER)
        val verb = verbFrame(flags)
        if (verb != null) return verb
        val modifier = flags and CASE_MASK
        val previous = history.getOrNull(history.lastIndex - 1)
        val previousVerb = previous?.let(dictionary::id)?.let { verbFrame(agreement(entry(it), MODIFIER)) }
        if (modifier != 0) {
            val prep = governed(previous?.lowercase())
            if (prep != 0) return government(history, history.lastIndex - 1, prep and modifier)
            val cases = previousVerb?.allowed?.and(modifier) ?: modifier
            return Expectation(cases)
        }
        if (previousVerb != null && previousVerb.objectCase != 0) {
            val lastRow = entry(id)
            val forms = agreement(lastRow)
            if (agreement(lastRow, PRIMARY_LEMMA) and ANIMATE != 0 &&
                forms and previousVerb.animateCase != 0) return Expectation(previousVerb.objectCase)
            if (forms and previousVerb.objectCase != 0) return previousVerb.copy(allowed = previousVerb.animateCase, objectCase = 0)
        }
        return null
    }

    private fun verbFrame(flags: Int): Expectation? {
        val case = (flags ushr VERB_CASE_SHIFT) and 7
        if (case == 0) return null
        val person = 15 shl (4 * case)
        val thing = if (flags and ALSO_ACCUSATIVE != 0) ACCUSATIVE else 0
        return Expectation(person or thing, animateCase = person, objectCase = thing, impliedSubject = flags and IMPLIED_SUBJECT != 0, contact = flags and CALL_VERB != 0)
    }

    /** A governed noun can borrow public continuations of a pronoun with the same case and agreement. */
    fun continuationPronoun(history: List<String>): String? {
        if (history.size < 2) return null
        val wanted = expected(history.dropLast(1)) ?: return null
        // Verb frames use ordinary object pronouns. Prepositions can require a different initial consonant.
        if (wanted.animateCase == 0) return null
        val id = dictionary.id(history.last()) ?: return null
        val row = entry(id)
        val mask = agreement(row) and caseFor(agreement(row, PRIMARY_LEMMA), wanted) and CASE_MASK
        val case = caseIndex(mask) ?: return null
        val genders = mask ushr (4 * case)
        var pronoun: String? = null
        for (gender in 0..3) if (genders and (1 shl gender) != 0) {
            val form = OBJECT_PRONOUNS[case][gender]
            if (pronoun != null && pronoun != form) return null
            pronoun = form
        }
        return pronoun?.takeUnless { it.equals(history.last(), ignoreCase = true) }
    }

    fun permitsNominativeSubject(history: List<String>): Boolean {
        val frame = expected(history) ?: return false
        return frame.animateCase != 0 && !frame.impliedSubject
    }

    private fun hasEveryCase(mask: Int): Boolean =
        (mask or (mask ushr 1) or (mask ushr 2) or (mask ushr 3)) and 0x111111 == 0x111111

    fun unclassified(word: String) = dictionary.id(word)?.let { agreement(entry(it)) == 0 } ?: true

    fun keepsLiteral(id: Int, history: List<String>): Boolean {
        val row = entry(id)
        val primary = agreement(row, PRIMARY_LEMMA)
        if (row and WORD_MASK == id + 1 && primary and PROPER != 0) return true
        val wanted = expected(history) ?: return false
        return dictionary.frequency(id) > 1 && agreement(row) and allowedFor(primary, wanted) != 0
    }

    fun neighboringEnding(raw: String, previous: String, taps: List<TypedLexicon.TapOption>): String? {
        val allowed = governed(previous.lowercase())
        if (allowed == 0) return null
        val id = dictionary.singleNeighborEnding(raw, taps) { agreement(entry(it), PRIMARY_LEMMA) and allowed != 0 } ?: return null
        val row = entry(id)
        val lemma = (row and WORD_MASK) - 1
        return dictionary.word(id).takeIf { agreement(row, PRIMARY_LEMMA) and PROPER == 0 &&
            lemma >= 0 && dictionary.sharesInflectionalStem(raw, lemma) }
    }

    fun capitalizedName(surface: String, previous: String? = null): String? {
        if (surface.isEmpty() || !surface.all(Char::isLowerCase)) return null
        val id = dictionary.id(surface) ?: return null
        val flags = agreement(entry(id), PRIMARY_LEMMA)
        if (flags and ONLY_PROPER == 0) {
            val context = previous?.lowercase() ?: return null
            val labeled = flags and GEO_NOMINATIVE != 0 && context in GEO_LABELS
            val location = flags and GEOGRAPHIC != 0 && context in PLACE_PREPOSITIONS &&
                dictionary.word(id).first().isUpperCase()
            if (!labeled && !location) {
                val prior = dictionary.id(context)?.let(::entry) ?: return null
                val priorName = agreement(prior, PRIMARY_LEMMA)
                val familyName = flags and SURNAME != 0 && dictionary.word(id).first().isUpperCase() &&
                    priorName and PERSON_NAME != 0 && (priorName and ONLY_PROPER != 0 || previous.first().isUpperCase())
                val recipient = flags and PERSON_NAME != 0 && flags and DATIVE != 0 &&
                    agreement(prior, MODIFIER) and CALL_VERB != 0
                if (!familyName && !recipient) return null
            }
        }
        return surface.replaceFirstChar(Char::uppercase)
    }

    private fun nominativeRow(surface: String, properOnly: Boolean): Int? {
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

    fun governedForm(surface: String, history: List<String>, onCommit: Boolean): String? {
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

    private fun displayForm(id: Int, flags: Int): String {
        val word = dictionary.word(id)
        return if (flags and ONLY_PROPER != 0) word.replaceFirstChar(Char::uppercase) else word
    }

    private fun allowedFor(flags: Int, wanted: Expectation): Int = when {
        wanted.animateCase == 0 -> wanted.allowed
        flags and ANIMATE != 0 || wanted.objectCase == 0 -> wanted.animateCase
        else -> wanted.objectCase
    }

    private fun caseFor(flags: Int, wanted: Expectation): Int =
        wanted.preferred.takeIf { it != 0 } ?: allowedFor(flags, wanted)

    private fun inflection(family: Int, mask: Int): Int? {
        val case = caseIndex(mask) ?: return null
        val allowed = (mask ushr (4 * case)) and 15
        val singular = allowed and 7
        val nominative = agreement(entry(family), PRIMARY_LEMMA) and 7
        val genders = (singular and nominative).takeIf { it != 0 } ?: singular
        val slot = if (genders == 0) 3 else Integer.numberOfTrailingZeros(genders)
        val key = (family.toLong() shl 5) or (case + 6 * slot).toLong()
        var low = 0
        var high = formCount
        while (low < high) {
            val mid = (low + high) ushr 1
            val item = data.getLong(formsAt + 8 * mid)
            val found = item ushr WORD_BITS
            if (found == key) return item.toInt() and WORD_MASK
            if (found < key) low = mid + 1 else high = mid
        }
        return null
    }

    private fun affinity(row: Int, mask: Int, learned: Set<Int>, exact: Int?): Int {
        if (agreement(row, PRIMARY_LEMMA) and mask == 0) return -1
        val family = row and WORD_MASK
        return when (family) {
            in learned -> 2
            exact -> 1
            else -> 0
        }
    }

    private fun reading(id: Int, row: Int, mask: Int, learned: Set<Int>, exact: Int?): Int {
        if (agreement(row, PRIMARY_LEMMA) and HAS_ALTERNATES == 0) return row
        var best = row
        var support = affinity(row, mask, learned, exact)
        if (support == 2 || support >= 0 && learned.isEmpty() && exact == null) return row
        var low = 0
        var high = alternates
        while (low < high) {
            val mid = (low + high) ushr 1
            if (data.getLong(alternatesAt + 8 * mid) ushr 32 < id.toLong()) low = mid + 1 else high = mid
        }
        while (low < alternates) {
            val item = data.getLong(alternatesAt + 8 * low++)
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

    fun complete(history: List<String>, prefix: String, personal: List<String>, allowed: (String) -> Boolean,
        cancelled: () -> Boolean = { false }): List<String> {
        if (prefix.length !in 2..32 || history.isEmpty()) return emptyList()
        val wanted = expected(history) ?: return emptyList()
        if (wanted.allowed == 0) return emptyList()
        val range = dictionary.prefixIds(prefix)
        if (range.isEmpty() || prefix.length == 2 && range.last - range.first >= 4096) return emptyList()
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
        for (id in range) {
            if (id and 127 == 0 && cancelled()) return emptyList()
            val row = entry(id)
            val cases = agreement(row)
            val familyId = (row and WORD_MASK) - 1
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
        if (best[0] < 0) return rankedForms.take(4).map { it.key }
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
        return (listOfNotNull(familyLead.takeIf { preferFamily }, secondReading, dictionary.word(best[0]), lemma,
            familyLead) + best.drop(1).filter { it >= 0 }.map(dictionary::word))
            .distinctBy(TypedLexicon::key).take(best.size)
    }

    private companion object {
        val OBJECT_PRONOUNS = arrayOf(
            arrayOf("он", "она", "оно", "они"), arrayOf("его", "её", "его", "их"),
            arrayOf("ему", "ей", "ему", "им"), arrayOf("его", "её", "его", "их"),
            arrayOf("им", "ей", "им", "ими"), arrayOf("нём", "ней", "нём", "них"),
        )
        const val HEADER = 56
        const val CASE_MASK = 0xffffff
        val TOPIC = setOf("о", "об", "обо")
        val WITH = setOf("с", "со")
        val COMPANION = setOf("рядом", "вместе", "наравне", "наедине", "наряду")
        val GEO_LABELS = setOf("город", "село", "деревня", "река", "озеро", "остров", "страна")
        val PLACE_PREPOSITIONS = setOf("в", "во", "на", "по", "из", "около", "возле", "через")
        const val CALL_VERB = 1 shl 29
        const val PERSON_NAME = 1 shl 29
        const val SURNAME = 1 shl 30
        const val GEOGRAPHIC = 1 shl 28
        const val GEO_NOMINATIVE = 1 shl 27
        const val ONLY_PROPER = 1 shl 26
        const val VERB_CASE_SHIFT = 24
        const val ALSO_ACCUSATIVE = 1 shl 27
        const val IMPLIED_SUBJECT = 1 shl 28
        const val PATTERN_BYTES = 12
        const val ALL_FORMS = 0
        const val MODIFIER = 4
        const val PRIMARY_LEMMA = 8
        const val PROPER = 1 shl 24
        const val HAS_ALTERNATES = 1 shl 25
        const val SINGULAR = 0x777777
        const val WORD_BITS = 20
        const val WORD_MASK = (1 shl WORD_BITS) - 1
        const val ANIMATE = Int.MIN_VALUE
        const val NOMINATIVE = 15
        const val GENITIVE = 15 shl 4
        const val DATIVE = 15 shl 8
        const val ACCUSATIVE = 15 shl 12
        const val INSTRUMENTAL = 15 shl 16
        const val PREPOSITIONAL = 15 shl 20
    }
}
