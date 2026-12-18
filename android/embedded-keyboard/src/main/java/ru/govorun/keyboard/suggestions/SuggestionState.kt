// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.view.inputmethod.InputConnection
import ru.govorun.keyboard.BackspaceEditing

internal data class ContinuationChoice(val history: List<String>, val generation: Long)
internal data class AcceptedCandidate(val connection: InputConnection, val end: Int, val word: String)
internal data class TypedCandidatePrefix(val text: String, val start: Int)

/** Everything published together by a typed or swipe suggestion result. */
internal data class SuggestionOffer(
    val words: List<String> = emptyList(),
    val original: String? = null,
    val recommendation: String? = null,
    val spaceCompletion: BackspaceEditing.TypedEvidence? = null,
    val typedPrefix: TypedCandidatePrefix? = null,
    val swipeAlternatives: List<String> = emptyList(),
    val alternateSpelling: String? = null,
    val learningWords: Map<String, String> = emptyMap(),
    val continuation: ContinuationChoice? = null,
    val systemWords: Set<String> = emptySet(),
    val typedLiteral: String? = null,
    val unlistedOriginal: Boolean = false,
) {
    val primaryWord: String?
        get() = words.getOrNull(if (typedLiteral != null && words.firstOrNull() == typedLiteral) 1 else 0)

    fun wordsForRow(dynamic: Boolean): List<String> {
        if (!dynamic || words.size < 2 || words.first() != (typedLiteral ?: original)) return words
        // Keep explicit dictionary enrollment reachable at the end of the scroller.
        val alternatives = words.drop(1)
        return if (unlistedOriginal) alternatives + words.first() else alternatives
    }
}

internal class SuggestionState {
    private var wordsOnly = SuggestionOffer()
    private var held: SuggestionOffer? = null
    private var waitingForCaret = false
    private var requestedRevision = -1L
    fun awaitResult(revision: Long) { requestedRevision = revision }
    fun awaitingResult(revision: Long) = requestedRevision == revision

    var offer = wordsOnly
        set(value) {
            requestedRevision = -1L
            held = null
            waitingForCaret = false
            field = value
        }
    var accepted: AcceptedCandidate? = null
    val visibleOffer get() = held ?: offer
    val holdingVisibleOffer get() = held != null

    fun holdVisibleOffer(previous: SuggestionOffer = visibleOffer) {
        held = previous.takeIf { it.words.isNotEmpty() }
    }

    fun clear(keepWords: Boolean, waitForCaret: Boolean = false) {
        val previous = visibleOffer.takeIf { keepWords || waitForCaret }
        val words = when {
            !keepWords -> emptyList()
            offer.systemWords.isEmpty() && offer.typedLiteral == null -> offer.words
            else -> offer.words.filterNot { it in offer.systemWords || it == offer.typedLiteral }
        }
        val prefix = offer.typedPrefix.takeIf { keepWords && words.isNotEmpty() }
        if (wordsOnly.words !== words || wordsOnly.typedPrefix != prefix) {
            wordsOnly = SuggestionOffer(words = words, typedPrefix = prefix)
        }
        offer = wordsOnly
        // The worker needs the reduced state, but it is not a new panel result.
        previous?.let(::holdVisibleOffer)
        // Moving the caret invalidates every action and prefix. Only the drawing survives.
        waitingForCaret = waitForCaret && held != null
        accepted = null
    }

    fun expireCaretHold(): Boolean {
        if (!waitingForCaret) return false
        waitingForCaret = false
        held = null
        return true
    }

    fun clearWords() {
        offer = offer.copy(words = emptyList(), typedLiteral = null, unlistedOriginal = false)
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
