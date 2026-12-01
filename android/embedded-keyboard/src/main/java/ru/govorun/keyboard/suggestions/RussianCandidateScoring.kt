package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p

internal fun RussianCorrectionRanker.baselineReplacement(surface: String, raw: String, history: List<String>, neighbors: List<Char?>,
    recoverEditedTriples: Boolean, taps: List<List<TypedLexicon.TapOption>>, rapidPair: Boolean,
    nearest: () -> RupPrefixSearch.Result, expired: () -> Boolean): String? {
    if (raw.length == 2) {
        return shortTaps.twoLetters(surface, raw, history, neighbors, taps, rapidPair).takeUnless { expired() }
    }
    val literal = dictionary.contextId(raw) ?: -1
    val inputEvidence = tables.evidence(raw, literal)
    val negative = negativeFlags(raw)
    val recognized = literal >= 0 || inputEvidence and 1 != 0 || negative and RussianCorrectionRanker.JOINED_NEGATIVE != 0
    val last = history.lastOrNull()?.let(dictionary::contextId)
    if (recognized && last == null) return null
    if (!surface.first().isUpperCase() && raw.length in 3..8) {
        if (last != null && (!recognized || raw.length >= 4)) {
            contextualReplacement(raw, literal, recognized, last, expired)?.let { return it }
        }
        if (!recognized && raw.length <= 5 && neighbors.size == raw.length && neighbors.any { it != null }) {
            val adjacent = dictionary.touchNeighborWord(raw, neighbors)
            if (adjacent != null && adjacent.all(Char::isLowerCase) &&
                (dictionary.id(adjacent)?.let(dictionary::frequency) ?: 0) >= 8_000 && !expired()) return adjacent
        }
    }
    if (expired()) return null
    val canSplit = !recognized && raw.length in 4..32
    if (canSplit && negative and RussianCorrectionRanker.SEPARATE_NEGATIVE != 0 && !expired()) {
        return surface.substring(0, 2) + " " + surface.substring(2)
    }
    val split = if (canSplit) boundaries.exact(surface, raw, last, expired) else null
    // An uncorroborated split competes with a real nearby-key word. Let the word
    // ranker decide whether there is enough evidence to change the original.
    val competingTap = split != null && raw.length <= 5 && neighbors.size == raw.length &&
        neighbors.any { it != null } && !boundaries.supportedByPrevious(last, split) &&
        dictionary.touchNeighborWord(raw, neighbors) != null
    if (split?.legacy == true && !competingTap) return split.text
    val repeated = if (canSplit) dictionary.repeatedLetterCorrection(surface, expired) else null
    if (repeated != null && split == null && last == null && neighbors.none { it != null }) return repeated
    val word = wordReplacement(raw, history, literal, inputEvidence, recognized, last, neighbors, nearest(), expired)
    if (expired()) return null
    if (competingTap) return word
    if (split != null && (word == null || split.text.split(' ').any { TypedLexicon.key(it) == TypedLexicon.key(word) }))
        return split.text
    if (word != null) return word
    // A short reduction can collide with a different typo. Use the previous word to support it.
    if (repeated != null && (raw.length > 5 || last == null || dictionary.id(repeated)?.let {
            context.count(last, it) > 0 || (conversation?.count(last, it) ?: 0) > 0
        } == true)) return repeated.takeUnless { expired() }
    if (!canSplit) return null
    return boundaries.edited(surface, raw, last, recoverEditedTriples, taps, expired)
        ?: dictionary.tapCorrection(surface, taps, expired)
}

internal fun RussianCorrectionRanker.contextualReplacement(raw: String, literal: Int, recognized: Boolean, previous: Int,
    expired: () -> Boolean): String? {
    val spoken = conversation ?: return null
    val inputCount = if (literal >= 0) dictionary.frequency(literal) else 0
    if (recognized && (literal < 0 || inputCount > 2_000 ||
            context.count(previous, literal) != 0 || spoken.count(previous, literal) != 0)) return null

    val maySubstituteTwo = !recognized && raw.length <= 5
    val minFrequency = maxOf(1_000L, 20L * inputCount)
    var result: String? = null
    for ((id, count) in spoken.following(previous, minimum = 24)) {
        if (expired()) return null
        val length = dictionary.characterCount(id)
        if (length != raw.length + 1 && (!maySubstituteTwo || length != raw.length)) continue
        if (dictionary.frequency(id) < minFrequency) continue
        val word = dictionary.word(id)
        if (word.any { !it.isLowerCase() }) continue
        val key = TypedLexicon.key(word)
        val omission = raw.length >= 4 && dictionary.missingAdjacentLetter(raw, key)
        val adjacentPair = maySubstituteTwo && count >= 32 &&
            dictionary.twoTapsShiftedTogether(raw, key) && context.count(previous, id) >= 80
        if (!omission && !adjacentPair) continue
        if (result != null && TypedLexicon.key(result) != key) return null
        result = result ?: word
    }
    if (result != null || recognized || raw.length < 4 || expired()) return result.takeUnless { expired() }

    // For an unknown spelling, a stored phrase can corroborate an interior omission
    // even when its first two words were pruned from the bigram table.
    for (id in spoken.trigramPrefixes(previous, minimum = 5, expired = expired).keys) {
        if (expired()) return null
        if (dictionary.characterCount(id) != raw.length + 1 || dictionary.frequency(id) < 1_000) continue
        val word = dictionary.word(id)
        if (word.any { !it.isLowerCase() }) continue
        val key = TypedLexicon.key(word)
        if (!dictionary.missingAdjacentLetter(raw, key)) continue
        if (result != null && TypedLexicon.key(result) != key) return null
        result = result ?: word
    }
    return result.takeUnless { expired() }
}

private fun RussianCorrectionRanker.wordReplacement(raw: String, history: List<String>, literal: Int, inputEvidence: Int,
    recognized: Boolean, last: Int?, neighbors: List<Char?>, candidates: RupPrefixSearch.Result, expired: () -> Boolean): String? {
    if (!candidates.complete || candidates.hits.isEmpty()) return null
    val inputFrequency = logFrequency(literal)
    val previous = history.getOrNull(history.size - 2)?.let(dictionary::contextId)
    val pairs = last?.let { context.following(it) }.orEmpty()
    val triples = if (previous != null && last != null) context.following(previous, last) else emptyMap()
    val inputPairCount = pairs[literal] ?: 0
    val inputTripleCount = triples[literal] ?: 0
    val inputPair = ln1p(inputPairCount.toDouble())
    val inputTriple = ln1p(inputTripleCount.toDouble())
    val inputs = FloatArray(RussianCorrectionRanker.FEATURES)
    val hidden = FloatArray(32)
    val reduced = FloatArray(16)
    val output = FloatArray(1)
    val useTouch = !recognized && raw.length in 3..5 && neighbors.size == raw.length

    fun score(id: Int, edits: Int): Float {
        val spelling = if (id < 0) raw else dictionary.word(id)
        val word = TypedLexicon.key(spelling)
        val limit = minOf(raw.length, word.length)
        var head = 0
        while (head < limit && raw[head] == word[head]) head++
        var tail = 0
        while (head + tail < limit && raw[raw.lastIndex - tail] == word[word.lastIndex - tail]) tail++
        val rawEnd = raw.length - tail
        val wordEnd = word.length - tail
        val position = if (head == 0) 0 else if (tail == 0) 2 else 1
        val noise = if (rawEnd - head <= 3 && wordEnd - head <= 3) {
            tables.errorCount(word, raw, head, wordEnd, rawEnd, position)
        } else 0f
        val price = if (rawEnd - head == 1 && wordEnd - head == 1) {
            prices[32 * (raw[head] - 'а') + (word[head] - 'а')]
        } else 0f
        val count = logFrequency(id)
        val flags = tables.evidence(word, id)
        val pair = ln1p((pairs[id] ?: 0).toDouble())
        val triple = ln1p((triples[id] ?: 0).toDouble())
        inputs[0] = bit(edits == 0)
        inputs[1] = edits.toFloat()
        inputs[2] = (edits.toDouble() / raw.length).toFloat()
        inputs[3] = raw.length.toFloat()
        inputs[4] = (word.length - raw.length).toFloat()
        inputs[5] = (head.toDouble() / raw.length).toFloat()
        inputs[6] = (tail.toDouble() / raw.length).toFloat()
        inputs[7] = count.toFloat()
        inputs[8] = (count - inputFrequency).toFloat()
        inputs[9] = bit(literal >= 0)
        inputs[10] = bit(inputEvidence and 1 != 0)
        inputs[11] = bit(flags and 1 != 0)
        inputs[12] = bit(inputEvidence and 2 != 0)
        inputs[13] = bit(flags and 2 != 0)
        inputs[14] = bit(spelling.first().isUpperCase() && spelling.drop(1).none(Char::isUpperCase))
        inputs[15] = noise
        inputs[16] = price
        inputs[17] = pair.toFloat()
        inputs[18] = (pair - inputPair).toFloat()
        inputs[19] = triple.toFloat()
        inputs[20] = (triple - inputTriple).toFloat()
        inputs[21] = bit(pairs.isNotEmpty())
        inputs[22] = bit(triples.isNotEmpty())
        for (i in inputs.indices) inputs[i] = ((inputs[i] - means[i]) / scales[i]).coerceIn(-8f, 8f)
        first.apply(inputs, hidden, true)
        second.apply(hidden, reduced, true)
        final.apply(reduced, output, false)
        return output[0]
    }

    var best = score(literal, 0)
    var runnerUp = Float.NEGATIVE_INFINITY
    var winner: RupPrefixSearch.Hit? = null
    for (hit in candidates.hits) {
        if (expired()) return null
        val value = score(hit.id, hit.distance)
        if (value > best) {
            runnerUp = best
            best = value
            winner = hit
        } else if (value > runnerUp) runnerUp = value
    }
    val selected = winner ?: return null
    if (expired()) return null
    // Require observed context in addition to a high model margin for a known spelling.
    if (recognized && (pairs[selected.id] ?: 0) <= inputPairCount &&
        (triples[selected.id] ?: 0) <= inputTripleCount) return null
    val spelling = dictionary.word(selected.id)
    val margin = best - runnerUp
    if (margin >= threshold) return spelling
    if (recognized) return null
    if (raw.length in 3..5 && selected.distance == 1 && !spelling.first().isUpperCase() &&
        selected.count >= 200 && margin >= 2.6f
    ) {
        fun support(id: Int) = maxOf((pairs[id] ?: 0).toLong(), 4L * (triples[id] ?: 0))
        val evidence = support(selected.id)
        if (evidence >= 20 && candidates.hits.none { it.id != selected.id && 2L * support(it.id) > evidence }) {
            return spelling.takeUnless { expired() }
        }
    }
    if (spelling.length != raw.length) return null
    val normalized = TypedLexicon.key(spelling)
    val changed = raw.indices.filter { raw[it] != normalized[it] }
    // Retain unambiguous phonetic name corrections and frequent adjacent-key slips.
    // The model must prefer this word to the literal and all other candidates.
    val position = changed.singleOrNull()
    val uniqueName = selected.distance == 1 && spelling.first().isUpperCase() && position != null &&
        (raw[position] == 'а' && normalized[position] == 'о' || raw[position] == 'о' && normalized[position] == 'а') &&
        candidates.hits.count { it.distance == 1 } == 1
    val keyboardSlip = raw.length >= 4 && selected.count >= TypedLexicon.MIN_TWO_EDIT_COUNT &&
        margin >= .55f && changed.size == selected.distance &&
        changed.all { dictionary.adjacentKeys(raw[it], normalized[it]) == true }
    val shortWord = useTouch && selected.distance == 1 && position != null && !spelling.first().isUpperCase() &&
        matchesNeighbor(neighbors, position, normalized[position]) &&
        selected.count >= TypedLexicon.MIN_TWO_EDIT_COUNT && margin >= 1.4f
    return spelling.takeIf { (uniqueName || keyboardSlip || shortWord) && !expired() }
}

private fun RussianCorrectionRanker.logFrequency(id: Int) = if (id < 0) 0.0 else ln1p(dictionary.frequency(id).toDouble())

private fun RussianCorrectionRanker.bit(value: Boolean) = if (value) 1f else 0f

private fun RussianCorrectionRanker.matchesNeighbor(neighbors: List<Char?>, position: Int, letter: Char): Boolean =
    neighbors.getOrNull(position)?.let { TypedLexicon.key(it.toString())[0] == letter } == true
