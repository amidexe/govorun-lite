// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.swipecore.PersonalWords

/** Classifies the same words and private context on the learning and prediction paths. */
internal class PersonalVocabulary(val words: PersonalWords, private val russian: Boolean,
    private val savedSpelling: (String) -> Boolean = { false },
    private val learnedFromTyping: (String) -> Boolean = { false },
    private val bundled: (String) -> Boolean) {
    data class Context(val words: List<String>, val privateWords: Set<String>)
    private val alphabet = if (russian) 'а'..'я' else 'a'..'z'
    private val vowels = if (russian) "аеёиоуыэюя" else "aeiouy"

    fun general(word: String): Boolean {
        if (KeyboardTextContext.isSingleDigit(word)) return true
        if (word.length !in 1..24 || !word.all(Char::isLetter) || word.drop(1).any(Char::isUpperCase)) return false
        val key = TypedLexicon.key(word)
        return key.all { it in alphabet } && (key.length < 3 || key.any { it in vowels }) && bundled(word)
    }

    // Short, unlisted Russian words need an explicit selection. Old passive records may still exist.
    fun allowsImplicitTyping(word: String) =
        !russian || word.length >= PersonalTypedWords.RECENT_WORD_LENGTH || general(word)

    fun containsLearnedWord(word: String) = words.contains(word) && allowsLearnedWord(word)

    fun recognizes(word: String) = general(word) || containsLearnedWord(word)

    private fun allowsLearnedWord(word: String) =
        !russian || word.length >= PersonalTypedWords.RECENT_WORD_LENGTH ||
            !learnedFromTyping(word) || general(word)

    private class IndexedWord(val entry: PersonalWords.Entry) {
        val key = TypedLexicon.key(entry.word)
    }

    private class PrefixIndex(val snapshot: List<PersonalWords.Entry>) {
        val words = snapshot.map(::IndexedWord)
        val byPrefix = words.groupBy { it.key.take(2) }
        val keys = words.mapTo(HashSet()) { it.key }
    }

    private var index: PrefixIndex? = null

    private fun prefixIndex(): PrefixIndex = synchronized(words) {
        val snapshot = words.entries()
        index?.takeIf { it.snapshot === snapshot } ?: PrefixIndex(snapshot).also { index = it }
    }

    fun learnedKeys(): Set<String> = prefixIndex().keys

    // A word passively promoted through repeated typing may itself be a typo.
    fun explicitMatches(prefix: String): Sequence<String> =
        prefixIndex().byPrefix[prefix].orEmpty().asSequence().map { it.entry.word }
            .filterNot(learnedFromTyping)

    fun completion(prefix: String, allowed: (String) -> Boolean, now: Long = System.currentTimeMillis()): String? {
        val key = TypedLexicon.key(prefix)
        val current = prefixIndex()
        val bucket = if (key.length < 2) current.words else current.byPrefix[key.take(2)].orEmpty()
        var first: PersonalWords.Entry? = null
        var latest: PersonalWords.Entry? = null
        for (item in bucket) {
            val entry = item.entry
            if (!item.key.startsWith(key) || !allowsLearnedWord(entry.word) || !allowed(entry.word)) continue
            if (first == null) first = entry
            if (latest == null || entry.sequence > latest.sequence) latest = entry
        }
        return (latest?.takeIf { now - it.lastSeen in 0L until 86_400_000L } ?: first)?.word
    }

    fun context(history: List<String>, allowed: (String) -> Boolean): Context {
        val protectedWords = mutableSetOf<String>()
        val tokens = history.flatMap { word ->
            // An unsaved spaced form still follows the ordinary word + single digit rule.
            if (' ' in word && !savedSpelling(word)) word.split(' ') else listOf(word)
        }
        val window = KeyboardTextContext.nameContextLength(tokens)?.let(tokens::takeLast) ?: tokens
        val safe = window.takeLastWhile { word ->
            allowed(word) && when {
                general(word) -> true
                containsLearnedWord(word) || word.any(Char::isDigit) && savedSpelling(word) ||
                    russian && (isUnlistedRussianNameContext(word) || KeyboardTextContext.isJoinedName(word)) -> {
                    protectedWords.add(word)
                    true
                }
                else -> false
            }
        }
        return Context(safe, protectedWords)
    }
}
