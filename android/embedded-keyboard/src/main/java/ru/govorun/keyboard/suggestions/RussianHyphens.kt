package ru.govorun.keyboard.suggestions

import java.util.Locale

/** Shared spellings for typing and swipe. Only listed or productive Russian forms enter the search. */
internal class RussianHyphens(
    private val lexicon: TypedLexicon?,
    ids: Sequence<Int> = emptySequence(),
    corpusFrequencies: Map<String, Int> = emptyMap(),
) {
    private data class Form(val text: String, val frequency: Int, val componentFrequency: Int) {
        val key = TypedLexicon.key(text)
        val joined = key.replace("-", "")
        val swipe = joined.replace('ъ', 'ь')
    }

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
        }.sortedWith(compareByDescending<Form> { it.frequency }
            .thenBy { it.key.length }.thenByDescending { it.componentFrequency })
    }
    private val joined = forms.groupBy(Form::joined)

    private val particlesByLength = particles.map { TypedLexicon.key(it).replace("-", "") }.distinct().groupBy(String::length)

    fun correction(word: String, adjacentTap: Boolean = false): String? {
        val typed = TypedLexicon.key(word)
        val spelling = when {
            typed in joined -> word
            adjacentTap && typed.length >= 7 && lexicon != null -> {
                // With one substitution, at least one of the two ends stays intact.
                // Search the productive particles only. Two plausible repairs keep the literal.
                val group = particlesByLength[typed.length] ?: return null
                var repaired: String? = null
                for (candidate in group) {
                    if (!typed.regionMatches(0, candidate, 0, 2) &&
                        !typed.regionMatches(typed.length - 2, candidate, typed.length - 2, 2)) continue
                    val first = typed.indices.firstOrNull { typed[it] != candidate[it] } ?: continue
                    if (!typed.regionMatches(first + 1, candidate, first + 1, typed.length - first - 1) ||
                        lexicon.adjacentKeys(typed[first], candidate[first]) != true) continue
                    if (repaired != null) return null
                    repaired = word.replaceRange(first, first + 1, candidate[first].toString())
                }
                repaired ?: return null
            }
            else -> return null
        }
        if (lexicon?.id(word) != null) return null
        val candidates = joined[TypedLexicon.key(spelling)] ?: return null
        val exact = candidates.filter { it.text.replace("-", "").equals(spelling, ignoreCase = true) }
        return (exact.ifEmpty { candidates }).singleOrNull()?.text
    }

    fun complete(prefix: String, limit: Int): List<String> {
        if (prefix.length < 3) return emptyList()
        val key = TypedLexicon.key(prefix)
        return forms.asSequence().filter {
            if ('-' in key) it.key.startsWith(key)
            else key.length > it.key.indexOf('-') && it.joined.startsWith(key)
        }.take(limit).map(Form::text).toList()
    }

    fun swipeCandidates(starts: Set<Char>, ends: Set<Char>): Map<String, Int> = buildMap {
        for (form in forms) if (form.swipe.first() in starts && form.swipe.last() in ends) {
            put(form.text, form.frequency)
        }
    }
}
