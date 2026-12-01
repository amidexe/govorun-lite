// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import kotlin.math.ln1p
import kotlin.math.sqrt

internal class CenteredRuntime(
    private val dictionary: TypedLexicon,
    private val model: CenteredNumericModel,
    private val neighbor: CenteredNeighborSearch,
) {
    private data class Edit(val length: Int, val cost: Double)
    private data class Candidate(val word: String, val id: Int, val edit: Edit)
    private enum class EditShape { INSERTION, NEIGHBOR, TRANSPOSITION, SOUND }
    private data class Acceptance(val score: Double, val lead: Double, val margin: Double)

    private class Ranking {
        var winner = -1
        var first = Double.NEGATIVE_INFINITY
        var second = Double.NEGATIVE_INFINITY

        fun consider(index: Int, score: Double) {
            if (score > first) {
                second = first
                first = score
                winner = index
            } else {
                second = maxOf(second, score)
            }
        }
    }
    private val alphabet = "абвгдежзийклмнопрстуфхцчшщыьэюя"
    private val rows = listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
    private val outerKeys = rows.flatMap { listOf(it.first(), it.last()) }.toSet()
    private val centers = buildMap {
        val offsets = doubleArrayOf(0.0, .25, .75)
        for ((row, letters) in rows.withIndex()) {
            letters.forEachIndexed { column, letter -> put(letter, column + offsets[row] to row) }
        }
    }
    private val distances = Array(32) { a -> DoubleArray(32) { b ->
        val first = centers['а' + a]
        val second = centers['а' + b]
        if (first == null || second == null) Double.POSITIVE_INFINITY else {
            val dx = first.first - second.first
            val dy = first.second - second.second
            val value = sqrt(dx * dx + dy * dy)
            value * value
        }
    } }

    private fun title(text: String): Boolean = text.firstOrNull()?.isUpperCase() == true && text.drop(1).all(Char::isLowerCase)

    fun spellingPrior(raw: String) = model.prior(raw)

    fun attestedSpelling(raw: String): Boolean {
        val prior = model.prior(raw)
        return prior.reference != 0 || prior.corpus > 0 || prior.conversation > 0
    }

    fun repeatedlyObserved(raw: String): Boolean {
        val prior = model.prior(raw)
        return prior.conversation >= ln1p(32.0) || prior.corpus >= ln1p(2.0)
    }

    fun unlikelySpelling(raw: String): Boolean {
        if (attestedSpelling(raw)) return false
        val characters = model.characters(raw, 0.0)
        return characters[1] < -4.0 || characters[2] < -9.0
    }

    fun replacement(raw: String, baseline: String?, validForm: Boolean, expired: () -> Boolean,
        split: MissingSpaceLexicon.Candidate? = null,
        rescue: StandaloneConsensusRescue? = null,
        trace: ((DoubleArray) -> Unit)? = null,
        contextScores: ((String, Float, Int) -> Unit)? = null,
        requireOneEdit: Boolean = false,
        phoneticSupport: ((String) -> Long)? = null,
        placeSpelling: String? = null,
    ): String? {
        if (raw.length !in 2..14 || raw.any { it !in alphabet } || expired()) return baseline
        val rawId = dictionary.preferredCorrectionId(raw)
        val prior = model.prior(raw)
        val recognized = validForm || rawId != null || prior.reference > 0
        if (requireOneEdit && recognized) return null
        val nearby = neighbor.find(raw, expired = expired)
        if (expired() || !nearby.complete) return baseline
        val extra = LinkedHashMap<String, Candidate>()
        fun add(surface: String) {
            if (surface == raw || surface in extra) return
            val id = dictionary.preferredCorrectionId(surface) ?: return
            val edit = alignment(raw, surface)
            if (edit.length <= 3 && edit.cost <= 3.25) extra[surface] = Candidate(surface, id, edit)
        }
        for (hit in nearby.hits) {
            if (expired()) return baseline
            add(hit.word)
        }
        for (i in raw.indices) {
            if (expired()) return baseline
            add(raw.removeRange(i, i + 1))
            if (i + 1 < raw.length) add(raw.substring(0, i) + raw[i + 1] + raw[i] + raw.substring(i + 2))
            for (letter in alphabet) {
                val head = raw.substring(0, i)
                add(head + letter + raw.substring(i))
                add(head + letter + raw.substring(i + 1))
            }
        }
        for (letter in alphabet) add(raw + letter)
        val ordinary = extra.values.sortedWith(compareBy<Candidate> { it.edit.cost }
            .thenByDescending { dictionary.frequency(it.id) }.thenBy { it.word }).take(60)
        val queue = LinkedHashMap<String, Candidate>()
        val old = baseline?.let(TypedLexicon::key)
        if (old != null && old != raw && old.all { it in 'а'..'я' }) {
            dictionary.preferredCorrectionId(old)?.let { id ->
                queue[old] = Candidate(old, id, alignment(raw, old))
            }
        }
        if (raw.length in 4..10 && rawId == null) {
            val previouslyFound = ordinary.map(Candidate::word).toSet()
            val mixed = neighbor.omissionAndNeighbor(raw, expired) ?: return baseline
            val selected = mixed.mapNotNull { possible ->
                val id = dictionary.preferredCorrectionId(possible) ?: return@mapNotNull null
                Candidate(possible, id, alignment(raw, possible))
            }.sortedWith(compareBy<Candidate> { it.edit.cost }
                .thenByDescending { dictionary.frequency(it.id) }.thenBy { it.word }).take(24)
            for (item in selected) if (item.word !in previouslyFound) queue.putIfAbsent(item.word, item)
        }
        ordinary.forEach { queue.putIfAbsent(it.word, it) }
        if (queue.isEmpty()) {
            return if (split != null && !expired()) split.text else baseline
        }
        val cheapest = if (split != null) queue.values.minOf { it.edit.cost } else 0.0
        val literal = Candidate(raw, rawId ?: -1, Edit(0, 0.0))
        val literalChar = model.characters(raw, prior.corpus)
        val crowd = ln1p(queue.size + 1.0)
        val initial = vector(raw, literal, literal, prior, prior, literalChar, literalChar, recognized, crowd, old)
        val original = model.score(initial)
        contextScores?.invoke(raw, original, 0)
        var first = Double.NEGATIVE_INFINITY
        var second = Double.NEGATIVE_INFINITY
        var winner: Candidate? = null
        val phoneticScores = phoneticSupport?.let { FloatArray(queue.size) }
        var scoreIndex = 0
        val alternatives = if (rescue != null) ArrayList<StandaloneConsensusRescue.Option>(queue.size) else null
        for (candidate in queue.values) {
            if (expired()) return baseline
            val sample = model.prior(candidate.word)
            val chars = model.characters(candidate.word, sample.corpus)
            val features = vector(raw, candidate, literal, prior, sample, literalChar, chars, recognized, crowd, old)
            val score = model.score(features)
            contextScores?.invoke(candidate.word, score, candidate.edit.length)
            if (phoneticScores != null) phoneticScores[scoreIndex++] = score
            alternatives?.add(StandaloneConsensusRescue.Option(candidate.word, candidate.id, score,
                FloatArray(features.size) { features[it].toFloat() }))
            val value = score.toDouble()
            if (value > first) {
                second = first
                first = value
                winner = candidate
            } else second = maxOf(second, value)
        }
        if (requireOneEdit) {
            if (expired()) return null
            val candidate = winner ?: return null
            if (candidate.edit.length == 1 && acceptsOneEdit(raw, candidate.word, first, first - original, first - second))
                return dictionary.word(candidate.id)
            if (phoneticScores == null) return null
            return supportedReplacement(raw, original, queue.values.toList(), phoneticScores,
                phoneticSupport, placeSpelling, expired)
        }
        if (trace != null) winner?.let {
            trace(doubleArrayOf(first - original, (first - second).coerceAtMost(25.0),
                it.edit.length.toDouble(), it.edit.cost, ln1p(dictionary.frequency(it.id).toDouble()), initial[14]))
        }
        val word = winner?.takeIf {
            val required = model.lead + if (recognized) model.knownPenalty else 0f
            val separation = model.gap + if (it.edit.length > 1) model.multiEditGap else 0f
            val lead = first.toFloat() - original
            val gap = first.toFloat() - (if (queue.size == 1) -20f else second.toFloat())
            lead >= required && gap >= separation
        }?.id?.let(dictionary::word)
        if (word != null || expired()) return word
        if (split != null && cheapest >= MINIMUM_WORD_EDIT_COST && first.toFloat() - original <= split.competingWordLimit)
            return split.text
        if (rescue == null || alternatives == null) return null
        val typed = StandaloneConsensusRescue.Option(raw, literal.id, original, FloatArray(initial.size) { initial[it].toFloat() })
        return rescue.replacement(typed, alternatives, expired)?.let(dictionary::word)
    }

    private fun editShape(raw: String, word: String): EditShape? {
        if (word.length == raw.length + 1) return EditShape.INSERTION
        if (word.length != raw.length) return null
        val changes = raw.indices.filter { raw[it] != word[it] }
        if (changes.size == 2) {
            val (first, second) = changes
            return EditShape.TRANSPOSITION.takeIf {
                second == first + 1 && raw[first] == word[second] && raw[second] == word[first]
            }
        }
        val index = changes.singleOrNull() ?: return null
        val left = centers[raw[index]] ?: return null
        val right = centers[word[index]] ?: return null
        val steps = kotlin.math.abs(left.first.toInt() - right.first.toInt()) + kotlin.math.abs(left.second - right.second)
        return if (steps == 1) EditShape.NEIGHBOR
        else EditShape.SOUND.takeIf { PHONETIC_GROUPS.any { raw[index] in it && word[index] in it } }
    }

    private fun acceptsOneEdit(raw: String, word: String, score: Double, lead: Double, gap: Double): Boolean =
        when (editShape(raw, word)) {
            EditShape.INSERTION -> score >= 4 && lead >= 5 && gap >= 3
            EditShape.TRANSPOSITION -> score >= 1 && lead >= 1 && gap >= 3
            EditShape.NEIGHBOR -> score >= 1 && lead >= 3 && gap >= 2
            else -> false
        }

    private fun supportedReplacement(raw: String, literal: Float, candidates: List<Candidate>,
        scores: FloatArray, support: (String) -> Long, placeSpelling: String?, expired: () -> Boolean): String? {
        val contextual = Ranking()
        val ranked = Ranking()
        val shapes = arrayOfNulls<EditShape>(candidates.size)
        val contextualScores = DoubleArray(candidates.size)
        for ((index, candidate) in candidates.withIndex()) {
            if (expired()) return null
            val value = scores[index] + ln1p(support(candidate.word).toDouble()).coerceAtMost(4.0)
            contextualScores[index] = value
            contextual.consider(index, value)
            val shape = if (candidate.edit.length == 1) editShape(raw, candidate.word) else null
            shapes[index] = shape
            // Keep other edits in the comparison with a lower prior.
            ranked.consider(index, value - if (shape == null) OTHER_EDIT_PENALTY else 0.0)
        }
        if (expired()) return null
        val first = candidates[contextual.winner]
        if (scores[contextual.winner] >= 0 && contextual.first >= 2 && contextual.first - literal >= 2 &&
            contextual.first - contextual.second >= 1 && first.edit.length == 1 && first.word.length == raw.length) {
            val index = raw.indices.singleOrNull { raw[it] != first.word[it] }
            if (index != null) {
                val soundsAlike = PHONETIC_GROUPS.any { raw[index] in it && first.word[index] in it }
                // A frequent first-key neighbor can win on its own when the literal is unknown.
                val firstKeySlip = index == 0 && shapes[contextual.winner] == EditShape.NEIGHBOR &&
                    dictionary.frequency(first.id) >= FIRST_KEY_MIN_FREQUENCY
                if (soundsAlike || firstKeySlip) return dictionary.word(first.id)
            }
        }
        if (placeSpelling != null) return placeSpelling
        val best = ranked.winner
        val shape = shapes[best] ?: return null
        val rule = ACCEPTANCE.getValue(shape)
        val lead = ranked.first - literal
        val margin = ranked.first - ranked.second
        if (scores[best] < rule.score || lead < rule.lead) return null
        if (margin < rule.margin) {
            if (shape != EditShape.NEIGHBOR || best != contextual.winner || scores[best] < 4 ||
                lead < 5 || margin < .75) return null
            if (!prefersOuterNeighbor(raw, best, candidates, shapes, contextualScores)) return null
        }
        return dictionary.word(candidates[best].id)
    }

    private fun prefersOuterNeighbor(raw: String, best: Int, candidates: List<Candidate>,
        shapes: Array<EditShape?>, scores: DoubleArray): Boolean {
        // The outer letter can land in the middle of its neighbor's key.
        val winner = candidates[best]
        val changed = raw.indices.first { raw[it] != winner.word[it] }
        if (raw[changed] !in outerKeys && winner.word[changed] !in outerKeys) return false
        val frequency = dictionary.frequency(winner.id).toLong()
        var hasCloseOmission = false
        for ((i, candidate) in candidates.withIndex()) {
            if (i == best || scores[best] - scores[i] >= 2) continue
            if (shapes[i] != EditShape.INSERTION || frequency < 8L * dictionary.frequency(candidate.id)) return false
            hasCloseOmission = true
        }
        return hasCloseOmission
    }

    private companion object {
        const val MINIMUM_WORD_EDIT_COST = 0.9
        const val OTHER_EDIT_PENALTY = 3.0
        const val FIRST_KEY_MIN_FREQUENCY = 8_000
        val PHONETIC_GROUPS = listOf("ао", "еия", "ую", "бп", "вф", "гк", "дт", "зс", "жш")
        // Calibrated on public text with separate spelling and literal-word controls.
        val ACCEPTANCE = mapOf(
            EditShape.INSERTION to Acceptance(2.0, 3.0, 2.5),
            EditShape.SOUND to Acceptance(0.0, 1.0, .75),
            EditShape.NEIGHBOR to Acceptance(0.0, 1.0, 2.5),
            EditShape.TRANSPOSITION to Acceptance(0.0, 3.0, 1.25),
        )
    }

    private fun vector(raw: String, option: Candidate, literal: Candidate, origin: CenteredNumericModel.Prior,
        prior: CenteredNumericModel.Prior, originalChars: DoubleArray, chars: DoubleArray, known: Boolean,
        crowd: Double, baseline: String?,
    ): DoubleArray {
        val word = option.word
        val same = word == raw
        val count = if (option.id >= 0) ln1p(dictionary.frequency(option.id).toDouble()) else 0.0
        val literalCount = if (literal.id >= 0) ln1p(dictionary.frequency(literal.id).toDouble()) else 0.0
        val minLength = minOf(raw.length, word.length)
        var head = 0
        while (head < minLength && raw[head] == word[head]) head++
        var tail = 0
        while (tail < minLength - head && raw[raw.lastIndex - tail] == word[word.lastIndex - tail]) tail++
        var sum = 0.0
        var maximum = 0.0
        var mismatches = 0
        var close = 0
        if (raw.length == word.length && word.all { it in alphabet }) {
            for (i in raw.indices) {
                if (raw[i] == word[i]) continue
                val d = distances[raw[i] - 'а'][word[i] - 'а']
                sum += d
                maximum = maxOf(maximum, d)
                mismatches++
                if (d <= 1.65) close++
            }
        }
        fun bit(value: Boolean) = if (value) 1.0 else 0.0
        val base = doubleArrayOf(
            bit(same), bit(!same && word == baseline), raw.length.toDouble(), (word.length - raw.length).toDouble(), crowd,
            count, literalCount, count - literalCount, prior.conversation, origin.conversation, prior.conversation - origin.conversation,
            prior.reference / 20.0, origin.reference / 20.0, (prior.reference - origin.reference) / 20.0,
            bit(known), bit(option.id >= 0 && title(dictionary.word(option.id))), option.edit.cost, option.edit.length.toDouble(),
            option.edit.cost / raw.length, head.toDouble() / raw.length, tail.toDouble() / raw.length,
            0.0, 0.0, // Edit-channel features are zero in the bundled model.
            sum, maximum, mismatches.toDouble(), close.toDouble(), *chars, *DoubleArray(6) { chars[it] - originalChars[it] },
        )
        val repeated = raw.zipWithNext().any { it.first == it.second }
        return base + doubleArrayOf(
            bit(head == 0), bit(tail == 0), bit(repeated), bit(word.zipWithNext().any { it.first == it.second }),
            if (word.length == raw.length) mismatches.toDouble() else -1.0,
            kotlin.math.abs(raw.length - word.length).toDouble(),
            ln1p(prior.reference.toDouble()), ln1p(origin.reference.toDouble()),
            bit(option.id >= 0), bit(literal.id >= 0),
            bit(raw.length == word.length + 1 && repeated),
            bit(raw.length + 1 == word.length && option.edit.length >= 2),
            bit(option.edit.cost < .8 && raw.length == word.length),
            bit((head.toFloat() / raw.length + tail.toFloat() / raw.length) >= .65),
        )
    }

    private fun alignment(raw: String, word: String): Edit {
        if (raw == word) return Edit(0, 0.0)
        val size = word.length + 1
        val stride = size + 1
        val cost = DoubleArray((raw.length + 1) * stride)
        val edits = IntArray(cost.size)
        for (j in 0 until size) {
            cost[j] = j * 1.12
            edits[j] = j
        }
        for (i in 1..raw.length) {
            val current = i * stride
            val previous = current - stride
            val got = raw[i - 1]
            val remove = if (i > 1 && raw[i - 2] == got) .58 else 1.12
            cost[current] = cost[previous] + remove
            edits[current] = i
            for (j in 1..word.length) {
                val expected = word[j - 1]
                val same = got == expected
                val distance = distances[got - 'а'][expected - 'а']
                val replacement = if (same) 0.0 else if (distance <= 1.65 * 1.65) .42 + .26 * distance else 1.45
                var minimum = cost[previous + j - 1] + replacement
                var length = edits[previous + j - 1] + if (same) 0 else 1
                fun competing(at: Int, delta: Double) {
                    val candidate = cost[at] + delta
                    val editCount = edits[at] + 1
                    if (candidate < minimum || candidate == minimum && editCount < length) {
                        minimum = candidate
                        length = editCount
                    }
                }
                competing(previous + j, remove)
                competing(current + j - 1, if (j > 1 && word[j - 2] == expected) .64 else 1.12)
                if (i >= 2 && j >= 2 && got == word[j - 2] && raw[i - 2] == expected) {
                    competing(previous - stride + j - 2, .76)
                }
                cost[current + j] = minimum
                edits[current + j] = length
            }
        }
        val last = raw.length * stride + word.length
        return Edit(edits[last], cost[last])
    }
}
