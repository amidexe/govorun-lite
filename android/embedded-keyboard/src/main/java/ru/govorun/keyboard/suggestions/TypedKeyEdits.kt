// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

internal fun TypedLexicon.adjacentTranspositions(typed: String, expired: () -> Boolean): List<Int> {
    val variant = typed.toCharArray()
    val ids = mutableListOf<Int>()
    for (i in 0 until typed.lastIndex) {
        if (expired()) return emptyList()
        if (typed[i] == typed[i + 1]) continue
        variant[i] = typed[i + 1]
        variant[i + 1] = typed[i]
        contextId(String(variant))?.let(ids::add)
        variant[i] = typed[i]
        variant[i + 1] = typed[i + 1]
    }
    return ids
}

internal fun TypedLexicon.missingAdjacentLetter(raw: String, word: String): Boolean {
    if (word.length != raw.length + 1) return false
    val index = raw.indices.firstOrNull { raw[it] != word[it] } ?: return false
    return index > 0 && raw.regionMatches(index, word, index + 1, raw.length - index) &&
        (adjacentKeys(raw[index - 1], word[index]) == true ||
            adjacentKeys(raw[index], word[index]) == true)
}

internal fun TypedLexicon.twoTapsShiftedTogether(raw: String, word: String): Boolean {
    if (raw.length != word.length) return false
    val changed = raw.indices.filter { raw[it] != word[it] }
    if (changed.size != 2 || changed[1] != changed[0] + 1) return false
    val (first, second) = changed
    val direction = horizontalNeighborDirection(raw[first], word[first]) ?: return false
    return horizontalNeighborDirection(raw[second], word[second]) == direction
}
