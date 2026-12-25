// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.util.Locale

/** Personal corrections are scored alongside the candidates from the base dictionary. */
internal class PersonalRanker(
    private val memory: PersonalWords?,
    private val index: WordIndex,
    private val decoder: BeamDecoder,
    private val alphabet: String = GestureInput.ALPHABET,
    private val gamma: Double = 0.1,
    private val lengthWeight: Double = 2.1745,
    private val frequencyWeight: Double = 0.5,
    private val keepDictionarySpelling: ((String, String) -> Boolean)? = null,
) {
    private inner class Word(
        val id: Int,
        val text: String,
        val frequency: Double,
        val entry: PersonalWords.Entry? = null,
        val explicit: Boolean = false,
    ) {
        val key = WordIndex.fold(text)
        val labels = IntArray(key.length) { alphabet.indexOf(key[it]) }
        val divisor = Math.pow(key.length.toDouble(), gamma)
        val frequencyScore = frequencyWeight * Math.log1p(frequency)
    }

    // PersonalWords publishes a new immutable list after edits, expiry or a clock rollback.
    private var snapshot: List<PersonalWords.Entry>? = null
    private var prepared = emptyMap<String, Word>()

    private fun personalWords(entries: List<PersonalWords.Entry>): Collection<Word> {
        if (entries === snapshot) return prepared.values
        val missing = entries.mapNotNull { if (it.key in prepared) null else it.key }
        val ids = decoder.wordIds(missing, alphabet)
        val frequencies = if (ids.isEmpty()) DoubleArray(0) else decoder.wordFrequencies(ids)
        var next = 0
        val updated = LinkedHashMap<String, Word>(entries.size)
        for (entry in entries) {
            val old = prepared[entry.key]
            updated[entry.key] = when {
                old == null -> {
                    val i = next++
                    prepare(entry, ids[i], frequencies[i])
                }
                old.entry === entry -> old
                else -> prepare(entry, old.id, old.frequency)
            }
        }
        prepared = updated
        snapshot = entries
        return updated.values
    }

    private fun prepare(entry: PersonalWords.Entry, id: Int, frequency: Double): Word {
        val text = entry.word
        val titleCase = text.length > 1 && text[0].isUpperCase() && text.substring(1) == text.substring(1).lowercase(Locale.ROOT)
        val preferDictionaryCase = entry.previousKey.isEmpty() && titleCase
        val checkSpelling = keepDictionarySpelling != null && text.any { it.lowercaseChar() in "её" }
        val canonical = if (id >= 0 && (preferDictionaryCase || checkSpelling)) index.word(id) else null
        val spelling = canonical?.takeIf {
            if (it.equals(text, ignoreCase = true)) preferDictionaryCase
            else checkSpelling && keepDictionarySpelling?.invoke(it, text) == true
        } ?: text
        return Word(id, spelling, frequency, entry)
    }

    fun rank(emissions: FloatArray, base: List<SwipeCandidate>, allowed: Boolean, boosts: Map<String, Double> = emptyMap(),
        explicitWords: List<String> = emptyList()): List<SwipeCandidate> {
        val entries = if (allowed && memory != null && memory.available()) memory.entries() else emptyList()
        if (entries.isEmpty() && explicitWords.isEmpty()) {
            snapshot = null
            prepared = emptyMap()
            if (boosts.isEmpty()) return base
            return base.map { SwipeCandidate(it.id, it.word, it.score + (boosts[it.word] ?: 0.0)) }.sortedByDescending { it.score }
        }

        val baseline = base.firstOrNull()?.let { WordIndex.fold(it.word) }.orEmpty()
        val learned = personalWords(entries)
        val union = LinkedHashMap<String, Word>(learned.size + base.size + explicitWords.size)
        val baseBoosts = HashMap<String, Double>()
        val baseFrequencies = decoder.wordFrequencies(IntArray(base.size) { base[it].id })
        for ((i, candidate) in base.withIndex()) {
            val word = Word(candidate.id, candidate.word, baseFrequencies[i])
            union[word.key] = word
            if (boosts.isNotEmpty()) baseBoosts[word.key] = boosts[candidate.word] ?: 0.0
        }
        for (word in learned) union[word.entry!!.key] = word
        for (text in explicitWords) {
            val key = WordIndex.fold(text)
            if (key.isEmpty() || key.any { it !in alphabet }) continue
            val old = union[key]
            if (old?.explicit == true) continue
            union[key] = Word(old?.id ?: -1, text, old?.frequency ?: 0.0, old?.entry, explicit = true)
        }

        val words = union.values.toList()
        val offsets = IntArray(words.size + 1)
        for (i in words.indices) offsets[i + 1] = offsets[i] + words[i].labels.size
        val labels = IntArray(offsets.last())
        for (i in words.indices) words[i].labels.copyInto(labels, offsets[i])
        val raw = ExactCtc.scores(emissions, labels, offsets)
        val time = memory?.now() ?: 0L
        val baselineIndex = words.indexOfFirst { it.key == baseline }
        val baselineEvidence = if (baselineIndex < 0) Double.NaN else raw[baselineIndex] / words[baselineIndex].key.length
        var preferred: Word? = null
        var preferredEvidence = Double.NEGATIVE_INFINITY
        val result = ArrayList<SwipeCandidate>()
        for (i in words.indices) {
            if (!raw[i].isFinite()) continue
            val word = words[i]
            val length = word.key.length
            val evidence = raw[i] / length
            if (word.explicit && baselineEvidence.isFinite() && evidence < baselineEvidence - 0.75) continue
            val comparable = !baselineEvidence.isFinite() || evidence >= baselineEvidence - 1.0
            if (baseline.isNotEmpty() && word.entry?.previousKey == baseline && (evidence > preferredEvidence ||
                        (evidence == preferredEvidence && word.entry.sequence > (preferred?.entry?.sequence ?: -1L)))) {
                preferred = word
                preferredEvidence = evidence
            }
            val bonus = if (comparable) maxOf(if (word.explicit) 2.5 else 0.0,
                minOf(6.0, 2.5 * Math.log1p(word.entry?.weightAt(time) ?: 0.0))) else 0.0
            val score = raw[i] / word.divisor + lengthWeight * length +
                    word.frequencyScore + bonus + (baseBoosts[word.entry?.key ?: word.key] ?: 0.0)
            result.add(SwipeCandidate(word.id, word.text, score, word.explicit || word.entry != null))
        }
        result.sortWith { a, b -> b.score.compareTo(a.score) }
        if (preferred != null && baselineEvidence.isFinite() && preferredEvidence >= baselineEvidence - minOf(1.0, preferred.entry!!.weightAt(time))) {
            val at = result.indexOfFirst { WordIndex.fold(it.word) == preferred.key }
            if (at > 0) {
                val score = result[0].score + 0.25
                val chosen = result.removeAt(at)
                result.add(0, SwipeCandidate(chosen.id, chosen.word, score, chosen.personal))
            }
        }
        return result
    }
}
