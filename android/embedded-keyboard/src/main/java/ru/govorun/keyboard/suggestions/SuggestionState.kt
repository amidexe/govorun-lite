// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.view.inputmethod.InputConnection

internal data class ContinuationChoice(val history: List<String>, val generation: Long)
internal data class AcceptedCandidate(val connection: InputConnection, val end: Int, val word: String)

/** Everything published together by a typed or swipe suggestion result. */
internal data class SuggestionOffer(
    val words: List<String> = emptyList(),
    val original: String? = null,
    val recommendation: String? = null,
    val swipeAlternatives: List<String> = emptyList(),
    val alternateSpelling: String? = null,
    val learningWords: Map<String, String> = emptyMap(),
    val continuation: ContinuationChoice? = null,
    val systemWords: Set<String> = emptySet(),
    val dictionaryWord: DictionaryWord? = null,
)

internal class SuggestionState {
    private var wordsOnly = SuggestionOffer()
    var offer = wordsOnly
    var accepted: AcceptedCandidate? = null

    fun clear(keepWords: Boolean) {
        val words = when {
            !keepWords -> emptyList()
            offer.systemWords.isEmpty() -> offer.words
            else -> offer.words.filterNot { it in offer.systemWords }
        }
        if (wordsOnly.words !== words) wordsOnly = SuggestionOffer(words = words)
        offer = wordsOnly
        accepted = null
    }

    fun clearWords() {
        offer = offer.copy(words = emptyList(), dictionaryWord = null)
    }

    fun hideContinuation(word: String) {
        offer = offer.copy(words = offer.words.filterNot { it == word })
    }

    fun forget(word: String) {
        fun matches(value: String) = value.equals(word, ignoreCase = true)
        offer = offer.copy(
            words = offer.words.filterNot(::matches),
            swipeAlternatives = offer.swipeAlternatives.filterNot(::matches),
            recommendation = offer.recommendation?.takeUnless(::matches),
            alternateSpelling = offer.alternateSpelling?.takeUnless(::matches),
        )
    }
}
