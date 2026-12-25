// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.ACCUSATIVE
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.DATIVE
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.INSTRUMENTAL
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.NOMINATIVE
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.PREPOSITIONAL
import ru.govorun.keyboard.suggestions.RussianCaseGovernment.governed

/** Case and agreement metadata attached to the IDs of the bundled typing lexicon. */
internal class RussianCaseCompletions(bytes: ByteArray, internal val dictionary: TypedLexicon,
    internal val corpus: RussianWordContext? = null, internal val names: RussianBoundaryGrammar? = null,
    internal val commonNames: Map<String, Int> = emptyMap(),
    private val patronymics: RussianNameForms? = null,
    private val patronymicSpellings: Set<String> = patronymics?.patronymicSpellingKeys().orEmpty(),
    loadSurnames: () -> RussianNameForms? = { null }) {
    private val surnames by lazy(loadSurnames)
    enum class NamePart { GIVEN, SURNAME, PATRONYMIC, ANY }
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val rowsAt: Int
    private val hintsAt: Int
    private val hints: Int
    private val alternatesAt: Int
    private val formsAt: Int
    private val formCount: Int
    internal val alternates: Int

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

    internal fun entry(id: Int) = data.getInt(rowsAt + 4 * id)
    internal fun agreement(row: Int, offset: Int = ALL_FORMS) =
        data.getInt(HEADER + PATTERN_BYTES * (row ushr WORD_BITS) + offset)
    fun prepositionGoverns(first: Int, second: Int): Boolean {
        val preposition = dictionary.word(first)
        return preposition != "это" && preposition != "нет" &&
            governed(preposition) and agreement(entry(second)) != 0
    }

    fun incompatibleAfterPreposition(preposition: String, word: String, allGovernedCases: Boolean = false): Boolean {
        val required = RussianCaseGovernment.prepositionCase(TypedLexicon.key(preposition))
        if (required == 0 || !allGovernedCases && caseIndex(required) == null) return false
        val id = dictionary.contextId(word) ?: return false
        val cases = if (allGovernedCases) restoredWordCases(word) else agreement(entry(id)) and CASE_MASK
        return if (cases != 0) cases and required == 0 else governed(TypedLexicon.key(word)) != 0
    }

    private fun restoredWordCases(word: String): Int {
        var cases = 0
        val explicitYo = word.contains('ё', ignoreCase = true)
        // An unmarked е can be a valid ё form with a different case.
        for (id in dictionary.prefixIds(word)) {
            if (dictionary.characterCount(id) != word.length) break
            if (!explicitYo || dictionary.word(id).equals(word, ignoreCase = true)) {
                cases = cases or (agreement(entry(id)) and CASE_MASK)
            }
        }
        return cases
    }

    fun locationPrepositionGoverns(first: Int, second: Int): Boolean =
        RussianCaseGovernment.locationCase(dictionary.word(first)) and agreement(entry(second)) != 0

    fun modifierAgreesWithNoun(first: Int, second: Int, allowed: Int = CASE_MASK): Boolean {
        val noun = entry(second)
        val modifier = agreement(entry(first), MODIFIER) and CASE_MASK
        return agreement(noun, MODIFIER) and CASE_MASK == 0 && agreement(noun, PRIMARY_LEMMA) and ONLY_PROPER == 0 &&
            modifier and agreement(noun) and allowed != 0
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

    fun preferredPlaceCase(history: List<String>, allowed: Int): Int {
        if (allowed == 0 || caseIndex(allowed) != null) return 0
        val prep = history.lastOrNull()?.let(dictionary::contextId) ?: return 0
        val head = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId) ?: return 0
        val row = entry(head)
        val noun = agreement(row, PRIMARY_LEMMA) and NOMINATIVE != 0 && agreement(row, MODIFIER) and CASE_MASK == 0
        if (!noun && names?.isFiniteVerb(head) != true) return 0
        return hint(prep, head + 1) and allowed
    }

    fun preferPlaceForms(words: List<String>, preferredCase: Int, literal: String): List<String> {
        if (preferredCase == 0 || words.size < 2) return words
        val preferred = mutableSetOf<Int>()
        val alternatives = mutableMapOf<String, Int>()
        for (word in words) {
            val id = dictionary.contextId(word) ?: continue
            if (!isPlaceOnly(id)) continue
            val row = entry(id)
            val family = row and WORD_MASK
            if (family == 0) continue
            if (agreement(row, PRIMARY_LEMMA) and preferredCase != 0) preferred.add(family)
            else if (!word.equals(literal, ignoreCase = true)) alternatives[word] = family
        }
        if (preferred.isEmpty() || alternatives.values.none { it in preferred }) return words
        val (retained, deferred) = words.partition { alternatives[it] !in preferred }
        return retained + deferred
    }

    internal data class Expectation(val allowed: Int, val preferred: Int = 0, val animateCase: Int = 0,
        val objectCase: Int = 0, val impliedSubject: Boolean = false, val contact: Boolean = false)

    internal fun caseIndex(mask: Int): Int? {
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

    internal fun expected(history: List<String>): Expectation? {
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
        return RussianCaseGovernment.objectPronoun(case, genders)
            ?.takeUnless { it.equals(history.last(), ignoreCase = true) }
    }

    fun permitsNominativeSubject(history: List<String>): Boolean {
        val frame = expected(history) ?: return false
        return frame.animateCase != 0 && !frame.impliedSubject
    }

    fun relativePronounAgreement(history: List<String>): Int {
        val noun = history.lastOrNull()?.let(dictionary::contextId)?.let(::entry) ?: return 0
        val nominative = agreement(noun) and NOMINATIVE
        if (nominative == 0 || noun and WORD_MASK == 0 || agreement(noun, MODIFIER) and CASE_MASK != 0) return 0
        val previous = history.getOrNull(history.lastIndex - 1)?.let(TypedLexicon::key) ?: return 0
        if (RussianCaseGovernment.prepositionCase(previous) != 0) return 0
        if (RussianCaseGovernment.isObliquePersonalPronoun(previous)) return nominative
        val id = dictionary.contextId(previous) ?: return 0
        val predicate = names?.verbMask(id) ?: 0
        val modifier = agreement(entry(id), MODIFIER) and NOMINATIVE
        // A coordinated or prepositional noun may not be the antecedent.
        return nominative and (predicate or modifier)
    }

    fun openingSubject(history: List<String>): Int {
        val grammar = names ?: return 0
        if (history.size !in 1..2) return 0
        val last = dictionary.contextId(history.last()) ?: return 0
        val subject = if (history.size == 1) last else {
            val first = dictionary.contextId(history.first()) ?: return 0
            when {
                grammar.isAdverb(last) -> first
                grammar.isAdverb(first) -> last
                else -> return 0
            }
        }
        if (grammar.isFiniteVerb(subject)) return 0
        return grammar.subjectMask(subject).takeIf { Integer.bitCount(it) == 1 } ?: 0
    }

    fun contradictsOpeningSubject(word: String, subject: Int): Boolean {
        val id = dictionary.contextId(word) ?: return false
        val verb = names?.verbMask(id) ?: 0
        return verb != 0 && verb and subject == 0 && agreement(entry(id)) and CASE_MASK == 0
    }

    fun preferAgreeingRelatives(words: List<String>, agreementMask: Int): List<String> {
        if (agreementMask == 0 || words.size < 2) return words
        var hasAgreeingRelative = false
        val (retained, deferred) = words.partition { word ->
            val id = dictionary.contextId(word) ?: return@partition true
            val row = entry(id)
            val family = row and WORD_MASK
            if (family == 0 || TypedLexicon.key(dictionary.word(family - 1)) != "который") return@partition true
            val cases = agreement(row) and CASE_MASK
            if (cases == 0) return@partition true
            val matches = (0..5).any { (cases ushr (it * 4)) and agreementMask != 0 }
            if (matches) hasAgreeingRelative = true
            matches
        }
        return if (hasAgreeingRelative && deferred.isNotEmpty()) retained + deferred else words
    }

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

    fun allowsRequestedPublicName(word: String, part: NamePart): Boolean = when (part) {
        NamePart.GIVEN -> TypedLexicon.key(word) in commonNames
        NamePart.SURNAME -> surnames?.containsSpelling(word) == true
        NamePart.PATRONYMIC -> patronymics?.containsSpelling(word) == true
        NamePart.ANY -> NamePart.entries.any { it != NamePart.ANY && allowsRequestedPublicName(word, it) }
    }

    fun allowsOrdinaryTypedName(word: String, prefix: String, preferKnownPeople: Boolean = false): Boolean =
        if (TypedLexicon.key(word) in patronymicSpellings) word.equals(prefix, ignoreCase = true)
        else allowsPublicName(word, preferKnownPeople)

    fun allowsStandalonePatronymic(word: String, prefix: String, part: NamePart? = null): Boolean {
        if (part == NamePart.PATRONYMIC || word.equals(prefix, ignoreCase = true)) return true
        if (TypedLexicon.key(word) in patronymicSpellings) return false
        val id = dictionary.id(word) ?: return true
        return !hasPatronymicTag(id, (entry(id) and WORD_MASK) - 1)
    }

    private fun hasPatronymicTag(id: Int, family: Int): Boolean = names?.let { grammar ->
        grammar.patronymicMask(id) != 0 || family >= 0 && grammar.patronymicMask(family) != 0
    } == true

    fun allowsPublicName(word: String, preferKnownPeople: Boolean = false): Boolean {
        val title = hasNameCase(word)
        if (!title && !preferKnownPeople) return true
        // The curated register includes forms whose lexicon row lacks a patronymic tag.
        if (patronymics?.containsSpelling(word) == true) return true
        val id = dictionary.id(word) ?: return !preferKnownPeople || !title
        val row = entry(id)
        val flags = agreement(row, PRIMARY_LEMMA)
        if (!title && !hasNameCase(dictionary.word(id))) return true
        if (flags and (PERSON_NAME or SURNAME) == 0) return !preferKnownPeople || isPlaceOnly(id)
        val family = (row and WORD_MASK) - 1
        val patronymic = hasPatronymicTag(id, family)
        if (flags and SURNAME != 0 && surnames?.containsSpelling(word) == true) return true
        return !patronymic && flags and PERSON_NAME != 0 && family >= 0 &&
            TypedLexicon.key(dictionary.word(family)) in commonNames
    }

    fun introducesProperContinuation(word: String): Boolean {
        val key = TypedLexicon.key(word)
        return key in GEO_LABELS || requestedNamePart(word) != null ||
            dictionary.contextId(key)?.let(::isUnambiguousGivenName) == true
    }

    fun requestedNamePart(word: String): NamePart? {
        val key = TypedLexicon.key(word)
        if (key == "зовут") return NamePart.GIVEN
        val lemma = dictionary.id(word)?.let { ((entry(it) and WORD_MASK) - 1).takeIf { id -> id >= 0 } }
            ?.let(dictionary::word)?.let(TypedLexicon::key) ?: key
        return when (lemma) {
            "имя" -> NamePart.GIVEN
            "фамилия" -> NamePart.SURNAME
            "отчество" -> NamePart.PATRONYMIC
            else -> null
        }
    }

    fun matchesNamePart(word: String, part: NamePart) = dictionary.id(word)?.let { matchesNamePart(it, part) } == true

    fun matchesNamePart(id: Int, part: NamePart): Boolean {
        val row = entry(id)
        val flags = agreement(row, PRIMARY_LEMMA)
        if (flags and NOMINATIVE == 0 || flags and PERSON_NAME == 0 && flags and SURNAME == 0) return false
        if (dictionary.word(id).any { it != '-' && it.lowercaseChar() !in 'а'..'я' && it.lowercaseChar() != 'ё' }) return false
        val family = (row and WORD_MASK) - 1
        val patronymic = hasPatronymicTag(id, family)
        return when (part) {
            NamePart.GIVEN -> !patronymic && flags and PERSON_NAME != 0
            NamePart.SURNAME -> !patronymic && flags and SURNAME != 0
            NamePart.PATRONYMIC -> patronymic
            NamePart.ANY -> true
        }
    }

    fun canIntroduceUnlistedPersonalName(previous: String): Boolean =
        TypedLexicon.key(previous) in PLACE_PREPOSITIONS || introducesProperContinuation(previous) ||
            isUnlistedRussianNameContext(previous) && dictionary.displayCase(previous)?.firstOrNull()?.isUpperCase() != false

    fun isUnambiguousGivenName(id: Int) = agreement(entry(id), PRIMARY_LEMMA).let {
        it and (PERSON_NAME or ONLY_PROPER) == (PERSON_NAME or ONLY_PROPER) && it and 7 != 0
    }
    fun isPlaceOnly(id: Int) =
        agreement(entry(id), PRIMARY_LEMMA) and (GEOGRAPHIC or PERSON_NAME or SURNAME) == GEOGRAPHIC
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

    fun agreeingNamePart(surface: String, history: List<String>, allowed: (String) -> Boolean,
        cancelled: () -> Boolean): List<RussianNameForms.Completion> {
        val readings = givenNameAgreement(surface, history)
        if (readings.isEmpty()) return emptyList()
        val patronymicWords = patronymics?.complete(surface, readings, allowed).orEmpty()
        if (cancelled()) return emptyList()
        val surname = surnames?.complete(surface, readings, allowed)?.firstOrNull()
        if (surname == null) return patronymicWords
        // Some prefixes match both roles. Keep a surname selectable without moving the lead patronymic.
        return (patronymicWords.take(2) + surname).distinctBy { TypedLexicon.key(it.word) }
    }

    internal fun allowedFor(flags: Int, wanted: Expectation): Int = when {
        wanted.animateCase == 0 -> wanted.allowed
        flags and ANIMATE != 0 || wanted.objectCase == 0 -> wanted.animateCase
        else -> wanted.objectCase
    }

    internal fun caseFor(flags: Int, wanted: Expectation): Int =
        wanted.preferred.takeIf { it != 0 } ?: allowedFor(flags, wanted)

    internal fun inflection(family: Int, mask: Int): Int? {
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

    internal fun alternateAt(index: Int) = data.getLong(alternatesAt + 8 * index)

    internal fun firstAlternate(id: Int): Int {
        var low = 0
        var high = alternates
        while (low < high) {
            val mid = (low + high) ushr 1
            if (alternateAt(mid) ushr 32 < id.toLong()) low = mid + 1 else high = mid
        }
        return low
    }

    data class Completions(val words: List<String> = emptyList(), val givenName: String? = null)

    internal companion object {
        private const val HEADER = 56
        const val CASE_MASK = 0xffffff
        private val TOPIC = setOf("о", "об", "обо")
        private val WITH = setOf("с", "со")
        private val COMPANION = setOf("рядом", "вместе", "наравне", "наедине", "наряду")
        private val GEO_LABELS = setOf("город", "село", "деревня", "река", "озеро", "остров", "страна")
        private val PLACE_PREPOSITIONS = setOf("в", "во", "на", "по", "из", "около", "возле", "через")
        private const val CALL_VERB = 1 shl 29
        const val PERSON_NAME = 1 shl 29
        private const val SURNAME = 1 shl 30
        private const val GEOGRAPHIC = 1 shl 28
        private const val GEO_NOMINATIVE = 1 shl 27
        const val ONLY_PROPER = 1 shl 26
        private const val VERB_CASE_SHIFT = 24
        private const val ALSO_ACCUSATIVE = 1 shl 27
        private const val IMPLIED_SUBJECT = 1 shl 28
        private const val PATTERN_BYTES = 12
        private const val ALL_FORMS = 0
        const val MODIFIER = 4
        const val PRIMARY_LEMMA = 8
        const val PROPER = 1 shl 24
        const val HAS_ALTERNATES = 1 shl 25
        const val SINGULAR = 0x777777
        private const val WORD_BITS = 20
        const val WORD_MASK = (1 shl WORD_BITS) - 1
        const val ANIMATE = Int.MIN_VALUE
    }
}
