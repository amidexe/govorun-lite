package ru.govorun.keyboard.suggestions

import java.util.Locale

/** Productive Russian spellings and attested compounds for keyboard suggestions. */
internal class RussianHyphens(
    private val lexicon: TypedLexicon?,
    ids: Sequence<Int> = emptySequence(),
    corpusFrequencies: Map<String, Int> = emptyMap(),
    aospCompletions: List<AttestedForm> = emptyList(),
) {
    data class AttestedForm(val text: String, val frequency: Int, val weight: Int, val typingOnly: Boolean = false)

    private data class Form(val text: String, val frequency: Int, val componentFrequency: Int, val aospWeight: Int = 0) {
        val key = TypedLexicon.key(text)
        val joined = key.replace("-", "")
        val swipe = joined.replace('ъ', 'ь')
    }

    private val byFrequency = compareByDescending<Form> { it.frequency }
        .thenByDescending { it.aospWeight }.thenBy { it.key.length }.thenByDescending { it.componentFrequency }

    private val particles = buildSet {
        val bases = ("кто кого кому кем ком что чего чему чем чём какой какая какое какие " +
            "какого каких какому каким какую какими каком какою чей чья чьё чье чьи " +
            "чьего чьей чьему чьим чью чьими чьих чьём чьем где куда откуда когда как зачем почему сколько").split(' ')
        for (base in bases) {
            for (suffix in listOf("то", "либо", "нибудь")) add("$base-$suffix")
        }
        for (base in "кто кого кому кем ком что чего чему чем чём какой какая какое какие какого каких какому каким какую какими каком где куда откуда когда как".split(' ')) {
            add("кое-$base")
        }
    }

    private val forms = buildMap {
        for (id in ids) {
            val word = checkNotNull(lexicon).word(id)
            put(word, lexicon.frequency(id))
        }
        for (word in listOf("из-за", "из-под", "всё-таки", "все-таки", "так-таки")) {
            putIfAbsent(word, 1)
        }
        for (word in particles) putIfAbsent(word, 1)
    }.let { dictionary ->
        val frequencies = HashMap<String, Int>()
        fun frequency(word: String): Int = frequencies.getOrPut(word) {
            lexicon?.contextId(word)?.let(lexicon::frequency) ?: 0
        }
        dictionary.map { (word, count) ->
            val corpusCount = corpusFrequencies[word.lowercase(Locale.ROOT)] ?: 0
            Form(word, maxOf(count, corpusCount), word.split('-').maxOf(::frequency))
        }.sortedWith(byFrequency)
    }
    private val attestedForms = aospCompletions.filterNot(AttestedForm::typingOnly)
        .map { Form(it.text, it.frequency, 0, it.weight) }
    private val correctionForms = (forms + attestedForms.filter { it.frequency > 1 && it.text.all { ch ->
        ch.isLowerCase() || ch == '-'
    } }).distinctBy(Form::text)
    private val joined = correctionForms.groupBy(Form::joined)
    private val typingForms by lazy {
        val typed = aospCompletions.filter(AttestedForm::typingOnly).map { Form(it.text, it.frequency, 0, it.weight) }
        (forms + attestedForms + typed).sortedWith(byFrequency).groupBy { it.key.take(2) }
    }
    private val joinedCompletions by lazy { correctionForms.sortedWith(byFrequency).groupBy { it.joined.take(2) } }
    private val swipeForms by lazy { attestedForms.filter { it.frequency > 1 }.groupBy { it.swipe.first() } }

    fun prepareTyping() {
        typingForms
        joinedCompletions
    }

    private val editableByLength = correctionForms.asSequence()
        .filter { it.text in particles || it.frequency >= MIN_EDITED_FREQUENCY }
        .map(Form::joined).distinct().groupBy(String::length)

    fun correction(word: String, adjacentTap: Boolean = false): String? {
        val typed = TypedLexicon.key(word)
        if ('-' in typed) return null
        val spelling = when {
            typed in joined -> word
            adjacentTap && typed.length >= 7 && lexicon != null -> {
                val group = editableByLength[typed.length] ?: return null
                var repaired: String? = null
                for (candidate in group) {
                    if (!typed.regionMatches(0, candidate, 0, 2) &&
                        !typed.regionMatches(typed.length - 2, candidate, typed.length - 2, 2)) continue
                    val first = typed.indices.firstOrNull { typed[it] != candidate[it] } ?: continue
                    val remaining = typed.lastIndex - first
                    val adjacentKey = typed.regionMatches(first + 1, candidate, first + 1, remaining) &&
                        lexicon.adjacentKeys(typed[first], candidate[first]) == true
                    val swapped = remaining > 0 && typed[first] == candidate[first + 1] &&
                        typed[first + 1] == candidate[first] &&
                        typed.regionMatches(first + 2, candidate, first + 2, remaining - 1)
                    if (!adjacentKey && !swapped) continue
                    if (repaired != null) return null
                    repaired = candidate
                }
                repaired ?: return null
            }
            else -> return null
        }
        if (lexicon?.contextId(word) != null) return null
        val candidates = joined[TypedLexicon.key(spelling)] ?: return null
        val exact = candidates.filter { it.text.replace("-", "").equals(spelling, ignoreCase = true) }
        return (exact.ifEmpty { candidates }).singleOrNull()?.text
    }

    fun mayHaveReadings(key: String) = key.length > 3 && joined[key]?.any { it.aospWeight != 0 } == true

    /** Dictionary membership alone is enough for the strip, never for a forced edit. */
    fun automatic(word: String, suggestion: String, ranker: RussianCorrectionRanker?,
        history: List<String> = emptyList(), counts: RussianContextCounts? = null,
        competing: (String) -> Unit = {}, ordinary: () -> String?): String? {
        val key = TypedLexicon.key(suggestion).replace("-", "")
        val form = joined[key]?.firstOrNull { it.text == suggestion } ?: return null
        // Very short strings can be a single missed key. Let the usual ranker
        // choose a common neighbour without granting a compound unconditional priority.
        if (word.length <= 3) {
            val raw = TypedLexicon.key(word)
            val candidate = ordinary() ?: return null
            val lex = lexicon ?: return null
            if (candidate.length != raw.length || raw.indices.count { raw[it] != candidate[it] } != 1) return null
            val index = raw.indices.first { raw[it] != candidate[it] }
            val id = lex.contextId(candidate) ?: return null
            return candidate.takeIf { lex.frequency(id) >= TypedLexicon.MIN_TWO_EDIT_COUNT &&
                lex.adjacentKeys(raw[index], candidate[index]) == true }
        }
        // Uncurated completions also contain common two-word sequences.
        if (form.aospWeight != 0 && ranker != null && lexicon != null) {
            val left = lexicon.contextId(form.key.substringBefore('-'))
            val right = lexicon.contextId(form.key.substringAfter('-'))
            if (left != null && right != null && ranker.context.count(left, right) > form.frequency)
                return ordinary()?.takeIf { TypedLexicon.key(it) == form.key.replace('-', ' ') }
            if (history.isNotEmpty() && TypedLexicon.key(word) == key && key.all { it in 'а'..'я' }) {
                val rival = contextualNeighbor(form, history, ranker, counts, left)
                if (rival != null) {
                    competing(rival)
                    return rival.takeIf { ordinary() == it }
                }
            }
        }
        // Preserve unambiguous exact compounds. A rare form must not win
        // over another spelling or repair a second error automatically.
        if (form.frequency < MIN_EDITED_FREQUENCY &&
            (form.frequency <= 1 || TypedLexicon.key(word) != key || ranker == null || ordinary() != null)) return null
        return suggestion
    }

    // Only the supplemental compounds need a tie-break with a one-key slip.
    // A phrase containing just the first part does not attest the compound.
    // Prefer it only when the alternative has no support at all. Counts from
    // different corpora have different scales, so compare presence, not totals.
    private fun contextualNeighbor(form: Form, history: List<String>, ranker: RussianCorrectionRanker,
        counts: RussianContextCounts?, firstPart: Int?): String? {
        val lex = ranker.dictionary
        val previous = history.last().takeIf { it.any(Char::isLetter) } ?: return null
        val last = lex.contextId(previous)
        fun follows(id: Int) = last != null && (ranker.context.count(last, id) > 0 ||
            (ranker.conversation?.count(last, id) ?: 0) > 0 || counts?.hasPair(last, id) == true)
        val componentOnly = firstPart != null && follows(firstPart)
        val match = ranker.tapCandidates.neighboringWords(form.joined, lex) { false }.singleOrNull { id ->
            lex.frequency(id) >= MIN_NEIGHBOR_FREQUENCY && lex.frequency(id) > form.frequency &&
                (!componentOnly || follows(id))
        }
        return match?.let(lex::word)
    }

    fun complete(prefix: String, limit: Int, allowed: (String) -> Boolean): List<String> {
        val key = TypedLexicon.key(prefix).replace('–', '-')
        val explicit = '-' in key
        if (key.length < if (explicit) 2 else 3) return emptyList()
        val matches = if (explicit) typingForms[key.take(2)].orEmpty().asSequence().filter { it.key.startsWith(key) }
        else joinedCompletions[key.take(2)].orEmpty().asSequence()
            .filter { key.length > it.key.indexOf('-') && it.joined.startsWith(key) }
        val permitted = matches.filter { allowed(it.text) }.distinctBy(Form::key)
        if (!explicit) return permitted.take(limit).map(Form::text).toList()
        val exact = permitted.firstOrNull { it.text.equals(prefix, ignoreCase = true) }
        val short = if (key.endsWith('-')) emptySequence() else permitted.filter { form ->
            form.frequency > 1 && form.key.length in key.length + 1..key.length + 2
        }
        return (listOfNotNull(exact).asSequence() + short + permitted).distinctBy(Form::key)
            .take(limit).map(Form::text).toList()
    }

    fun rankCompletions(prefix: String, words: List<String>, limit: Int, allowed: (String) -> Boolean): List<String> {
        val key = TypedLexicon.key(prefix)
        if (key.length < 2 || '-' in key) return words
        if ((lexicon?.id(prefix)?.let(lexicon::frequency) ?: 0) >= MIN_EDITED_FREQUENCY) return words
        // A complete first component is evidence for one common compound when the hyphen is still missing.
        val compound = typingForms[key.take(2)].orEmpty().asSequence().takeWhile { it.frequency >= MIN_EDITED_FREQUENCY }
            .firstOrNull { it.key.startsWith(key) && it.key.indexOf('-') == key.length && allowed(it.text) }
            ?: return words
        return (words.asSequence().map { word -> word to (lexicon?.id(word)?.let(lexicon::frequency) ?: 0) } +
            (compound.text to compound.frequency)).sortedByDescending { it.second }
            .map { it.first }.distinctBy(TypedLexicon::key).take(limit).toList()
    }

    fun swipeCandidates(starts: Set<Char>, ends: Set<Char>): Map<String, Int> = buildMap {
        for (form in forms) if (form.swipe.first() in starts && form.swipe.last() in ends) {
            put(form.text, form.frequency)
        }
    }

    fun attestedSwipeCandidates(starts: Set<Char>, ends: Set<Char>): Map<String, Int> = buildMap {
        for (start in starts) for (form in swipeForms[start].orEmpty()) {
            if (form.swipe.last() in ends) put(form.text, form.frequency)
        }
    }

    companion object {
        private const val MIN_EDITED_FREQUENCY = 100

        fun readAospCompletions(bytes: ByteArray): List<AttestedForm> =
            bytes.toString(Charsets.UTF_8).lineSequence().filter(String::isNotEmpty).map { row ->
                val fields = row.split('\t', limit = 4)
                require(fields.size in 3..4 && '-' in fields[0] && (fields.size == 3 || fields[3] == "typed"))
                val (word, frequency, weight) = fields
                AttestedForm(word, frequency.toInt().also { require(it >= 0) },
                    weight.toInt().also { require(it in 1..255) }, typingOnly = fields.size == 4)
            }.toList()
    }
}
