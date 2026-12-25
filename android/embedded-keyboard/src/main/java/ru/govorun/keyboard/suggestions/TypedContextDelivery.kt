// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.os.Handler

/** Keep the best eligible fallback and publish at most one contextual row per request.
 * Mutable state is read and written only by callbacks on the main looper after construction. */
internal class TypedContextDelivery(
    private val main: Handler,
    prepared: ContextualPrefixRanker.Ranking,
    reuseContext: Boolean,
    private val attestedContinuation: Boolean,
    private val hasContextRanker: Boolean,
    private val current: () -> Boolean,
    private val allowedRanked: (List<String>) -> List<String>,
    private val publish: (List<String>, List<String>) -> Unit,
) {
    private var delivered = false
    private var fallbackWords = allowedRanked(prepared.words).takeIf { reuseContext || it.size >= 3 }.orEmpty()
    private var fallbackNative = allowedRanked(prepared.nativeWords)

    private fun publishRanked(words: List<String>, native: List<String>) {
        if (!current() || delivered) return
        delivered = true
        publish(words, native)
    }

    private fun eligibleRanking(predicted: ContextualPrefixRanker.Ranking): List<String> =
        if (!attestedContinuation || predicted.usesCausalSource) allowedRanked(predicted.words) else emptyList()
    private fun eligibleNative(predicted: ContextualPrefixRanker.Ranking, words: List<String>): List<String> =
        when {
            words.isEmpty() || !hasContextRanker -> emptyList()
            predicted.nativeWords === predicted.words -> words
            else -> allowedRanked(predicted.nativeWords)
        }
    val fallback = Runnable { publishRanked(fallbackWords, fallbackNative) }
    fun rememberFallback(predicted: ContextualPrefixRanker.Ranking) {
        val filtered = eligibleRanking(predicted)
        if (filtered.isEmpty()) return
        val native = eligibleNative(predicted, filtered)
        main.post {
            if (!current() || delivered) return@post
            fallbackWords = filtered
            fallbackNative = native
        }
    }
    fun publishContext(predicted: ContextualPrefixRanker.Ranking) {
        val filtered = eligibleRanking(predicted)
        val native = eligibleNative(predicted, filtered)
        main.post {
            if (!current() || delivered) return@post
            main.removeCallbacks(fallback)
            if (filtered.isEmpty()) publishRanked(fallbackWords, fallbackNative)
            else publishRanked(filtered, native)
        }
    }
}
