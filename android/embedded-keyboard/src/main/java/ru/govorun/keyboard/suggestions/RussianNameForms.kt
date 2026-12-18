// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

/** Six attested singular case forms for each linked OpenCorpora name. */
internal class RussianNameForms(bytes: ByteArray) {
    data class NameAgreement(val gender: Int, val cases: Int, val frequency: Long)
    data class Completion(val word: String, val otherCases: Set<String>)

    private data class Paradigm(val gender: Int, val frequency: Int, val forms: List<String>)
    private data class Spelling(val key: String, val family: Int)
    private data class Choice(val form: String, val literalFamily: Boolean, val allCases: Boolean,
        val evidence: Long, val paradigm: Paradigm)

    private val paradigms = bytes.decodeToString().lineSequence().filter(String::isNotEmpty).map { line ->
        val fields = line.split('\t')
        require(fields.size == 8)
        val gender = fields[0].toInt()
        val frequency = fields[1].toInt()
        require(gender in 1..2 && frequency >= 0)
        Paradigm(gender, frequency, fields.drop(2))
    }.toList()

    private val bySpelling = paradigms.flatMapIndexed { index, paradigm ->
        paradigm.forms.map(TypedLexicon::key).distinct().map { key -> Spelling(key, index) }
    }.sortedBy { it.key }

    fun containsSpelling(word: String): Boolean {
        val key = TypedLexicon.key(word)
        return bySpelling.binarySearch { it.key.compareTo(key) } >= 0
    }

    /** Identify alternate and plural spellings when filtering ordinary suggestions. */
    fun patronymicSpellingKeys(): Set<String> = buildSet {
        bySpelling.forEach { add(it.key) }
        for (paradigm in paradigms) {
            val name = TypedLexicon.key(paradigm.forms.first())
            val feminine = paradigm.gender == 2
            val stem = if (feminine) name.removeSuffix("а") else name
            val endings = if (feminine) listOf("ою", "ам", "ами", "ах") else listOf("и", "ей", "ам", "ами", "ах")
            for (ending in endings) add(stem + ending)
        }
    }

    fun complete(prefix: String, readings: List<NameAgreement>, allowed: (String) -> Boolean): List<Completion> {
        val key = TypedLexicon.key(prefix)
        val start = bySpelling.binarySearch { it.key.compareTo(key) }.let { match ->
            if (match < 0) -match - 1 else {
                var first = match
                while (first > 0 && bySpelling[first - 1].key == key) first--
                first
            }
        }
        val families = LinkedHashMap<Int, Boolean>()
        for (index in start until bySpelling.size) {
            val spelling = bySpelling[index]
            if (!spelling.key.startsWith(key)) break
            if (index - start >= 256) return emptyList()
            families.merge(spelling.family, spelling.key == key, Boolean::or)
        }
        val choices = ArrayList<Choice>()
        for ((family, literalFamily) in families) {
            val paradigm = paradigms[family]
            for (reading in readings) {
                if (paradigm.gender != reading.gender) continue
                val matching = paradigm.forms.filterIndexed { case, _ ->
                    reading.cases and (reading.gender shl (4 * case)) != 0
                }
                val allCases = matching.distinctBy(TypedLexicon::key).size == 1
                for (form in matching) {
                    if ((literalFamily || TypedLexicon.key(form).startsWith(key)) && allowed(form)) {
                        choices += Choice(form, literalFamily, allCases, reading.frequency + 16L * paradigm.frequency, paradigm)
                    }
                }
            }
        }
        return choices.sortedWith(compareByDescending<Choice> { it.literalFamily }
            .thenByDescending { it.allCases }.thenByDescending { it.evidence }.thenBy { it.form })
            .distinctBy { TypedLexicon.key(it.form) }.take(3).map { choice ->
                // A spelling may represent more than one case. Keep it if any reading admits it.
                val paradigm = choice.paradigm
                val cases = readings.asSequence().filter { it.gender == paradigm.gender }
                    .fold(0) { all, reading -> all or reading.cases }
                val compatible = paradigm.forms.mapIndexedNotNull { case, form ->
                    if (cases and (paradigm.gender shl (4 * case)) != 0) TypedLexicon.key(form) else null
                }.toSet()
                Completion(choice.form, paradigm.forms.mapTo(mutableSetOf(), TypedLexicon::key) - compatible)
            }
    }
}
