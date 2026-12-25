package ru.govorun.keyboard.suggestions

/** Check the two horizontal neighbors of each key without starting the contextual search. */
internal fun RussianCorrectionRanker.decisiveNeighborReplacement(
    surface: String, history: List<String>, counts: RussianContextCounts?,
    expired: () -> Boolean, offer: ((String) -> Unit)? = null,
): String? {
    if (surface.length !in 6..14 || surface.drop(1).any { it !in 'а'..'я' }) return null
    val raw = TypedLexicon.key(surface)
    if (!unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
    if (exactNegativeSplit(raw) != null) return null

    val letters = raw.toCharArray()
    var best = -1
    var bestCount = 0
    var runnerUp = 0
    for (index in letters.indices) {
        val original = letters[index]
        for (direction in -1..1 step 2) {
            val neighbor = dictionary.horizontalNeighbor(original, direction) ?: continue
            letters[index] = neighbor
            val id = dictionary.id(String(letters)) ?: continue
            val count = dictionary.frequency(id)
            if (count > bestCount) {
                runnerUp = bestCount
                bestCount = count
                best = id
            } else {
                runnerUp = maxOf(runnerUp, count)
            }
        }
        letters[index] = original
    }
    if (bestCount < MIN_COMMON_TAP_COUNT || bestCount < 8L * runnerUp) return null
    // A horizontal neighbour can also be a missing letter or a more
    // plausible vertical tap. Do not select solely among horizontal keys.
    val word = dictionary.word(best)
    if (!word.all(Char::isLowerCase) || !dictionary.predictions.allows(word) || expired()) return null
    val single = search.find(raw, 1, 24, 8_000, expired)
    if (!single.complete || expired()) return null
    if (single.hits.none { it.id != best && 8L * it.count >= bestCount }) return word
    // Keep an attested inflection if none of its rivals fits the longer context.
    if (history.size >= 2 && counts?.hasLongContext(history, best) == true &&
        single.hits.none { it.id != best && counts.hasLongContext(history, it.id) } && !expired()) return word
    if (preferredContinuation(history, counts, best, single, expired) &&
        (1..raw.lastIndex).none { raw[it] == raw[it - 1] }) return word
    offer?.invoke(word)
    return null
}
