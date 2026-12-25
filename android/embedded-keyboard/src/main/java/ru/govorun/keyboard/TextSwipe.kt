// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import ru.govorun.keyboard.suggestions.SwipeScoring

// Apply the same final filter to the ordinary candidates, too. The internal
// decoder also uses this predicate when proposing contextual alternatives.
internal fun KeyboardSwipeEngine.Result?.visibleSwipeWords(
    preferred: String? = null, permitted: (String) -> Boolean,
): List<String> = (listOfNotNull(preferred) + this?.words.orEmpty()).distinct().filter(permitted)

/** Shared entry point for ordinary text and practice. Only the already typed
 * prefix travels with a gesture. An exercise's answer is checked by its UI. */
internal fun KeyboardSwipeEngine.decodeTextSwipe(
    points: List<TracePoint>, bounds: Map<Char, FloatArray>, personalize: Boolean,
    history: List<String>, explicitWords: List<String>, scoring: () -> SwipeScoring,
    prose: Boolean = true, alignSearch: Boolean = false, permitted: (String) -> Boolean,
): KeyboardSwipeEngine.Result {
    val prefix = history.takeLast(3)
    val context = if (prose && prefix.isNotEmpty()) scoring() else null
    return decodeResult(points, bounds, personalize, prefix, explicitWords,
        restoreYo = prose, restoreBoundaries = prose, alignSearch = alignSearch,
        swipeScores = context?.scorer(prefix),
        passageMargin = if (context == null) null else { first, second ->
            context.swipeMargin(prefix, first, second)
        }, permitted = permitted)
}
