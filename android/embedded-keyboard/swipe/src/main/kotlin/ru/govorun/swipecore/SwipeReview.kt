// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

/**
 * One call on the language worker. Older scorers can still take just the
 * ordinary list. The fast hint and the exact scores use the same history.
 */
class SwipeContextScorer(
    internal val evaluate: (SwipeReview) -> SwipeReview.Response?,
) : (List<String>) -> DoubleArray? {
    override fun invoke(words: List<String>): DoubleArray? =
        evaluate(SwipeReview(words, null))?.scores

    /** Compare one attested continuation alongside the full shortlist. Report
     * only a completed request on the caller's thread, never a late worker result. */
    fun considering(word: String, onCompared: (List<String>, DoubleArray) -> Unit) =
        SwipeContextScorer { request ->
            val answer = evaluate(request.considering(word))
            answer?.comparison?.let { (words, scores) -> onCompared(words, scores) }
            answer
        }
}

class SwipeReview internal constructor(
    val words: List<String>,
    private val priority: DoubleArray?,
    private val alternative: String? = null,
) {
    internal fun considering(word: String) = SwipeReview(words, priority, word)

    class Response internal constructor(
        internal val order: IntArray,
        internal val hints: DoubleArray?,
        internal val scores: DoubleArray,
        internal val comparison: Pair<List<String>, DoubleArray>? = null,
    )

    /** The first six entries are the original shortlist. Keep its three
     * entries in place. Only score full spellings once. */
    fun rank(hints: DoubleArray?, score: (List<String>) -> DoubleArray?): Response? {
        val n = words.size
        if (n !in 2..18) return null
        val order = IntArray(minOf(6, n)) { it }
        val signal = hints?.takeIf { priority?.size == n && it.size == n && it.all(Double::isFinite) }
        if (priority != null && signal != null) {
            val combined = DoubleArray(n) { priority[it] + 1.5 * signal[it] }
            for (i in 4 until n) {
                var j = minOf(i, 6)
                while (j > 3 && combined[i] > combined[order[j - 1]]) {
                    if (j < 6) order[j] = order[j - 1]
                    j--
                }
                if (j < 6) order[j] = i
            }
        }
        val selected = order.map { words[it] }
        val append = alternative != null && alternative !in selected
        val batch = if (append) selected + checkNotNull(alternative) else selected
        val scores = score(batch) ?: return null
        if (scores.size != batch.size || scores.any { !it.isFinite() }) return null
        val evidence = signal?.let { values -> DoubleArray(order.size) { values[order[it]] } }
        if (alternative == null) return Response(order, evidence, scores)
        // Never associate a supplemental spelling with another route's CTC score.
        return Response(order, evidence, scores.copyOf(order.size), batch to scores)
    }
}
