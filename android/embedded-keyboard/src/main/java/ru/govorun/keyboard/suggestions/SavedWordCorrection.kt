// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

/** Keep both ends and the initial pair. The dictionary, including the
 * personally saved spelling, must give one unambiguous reading. */
internal fun uniqueSavedNeighbor(key: String, entries: Sequence<String>, adjacent: (Char, Char) -> Boolean): String? {
    if (key.length !in 5..14 || key.any { it !in 'а'..'я' }) return null
    var best: String? = null
    for (word in entries) {
        if (word.length != key.length || word.last() != key.last() ||
            word[0] != key[0] || word[1] != key[1] || word.any { it !in 'а'..'я' }) continue
        if (word == key) return null
        var changed = false
        for (i in 2 until key.lastIndex) {
            if (word[i] == key[i]) continue
            if (changed || !adjacent(key[i], word[i])) {
                changed = false
                break
            }
            changed = true
        }
        if (!changed) continue
        if (best != null && best != word) return null
        best = word
    }
    return best
}

// Runs only on the word-boundary worker. The editor never waits for it.
internal fun CorrectionData.savedNeighbor(input: String, system: SystemDictionaryWords.Language): String? {
    if (input.length !in 5..14 || input.drop(1).any(Char::isUpperCase)) return null
    if (system === SystemDictionaryWords.Language.EMPTY && !vocabulary.words.hasEntries()) return null
    val dictionary = lexicon ?: return null
    val key = TypedLexicon.key(input)
    if (system.protects(key) || vocabulary.recognizes(key) || dictionary.contextId(key) != null ||
        ranker?.literalForms?.protects(key) != false || dictionary.competingStem(key) != null) return null
    val prefix = key.take(2)
    val entries = vocabulary.explicitMatches(prefix) + system.savedMatches(prefix)
    return uniqueSavedNeighbor(key, entries) { typed, intended ->
        dictionary.horizontalNeighborDirection(typed, intended) != null
    }
}
