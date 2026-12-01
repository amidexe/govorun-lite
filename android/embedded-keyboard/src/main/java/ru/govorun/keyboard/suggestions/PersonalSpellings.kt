// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import ru.govorun.swipecore.PersonalWords

/** Literal spellings offered in the tap suggestion strip. */
internal object PersonalSpellings {
    fun accepts(word: String, russian: Boolean): Boolean =
        isCode(word, russian) || (word.length >= 2 && word.drop(1).any(Char::isUpperCase) &&
            word.all { isLetter(it, russian) } && word.length <= 32)

    fun codeAtEnd(before: CharSequence, reachesStart: Boolean, russian: Boolean): String? {
        if (before.isEmpty() || !before.last().isLetterOrDigit()) return null
        val tokenStart = before.indexOfLast(Char::isWhitespace) + 1
        val token = before.subSequence(tokenStart, before.length).toString()
        if (isCode(token, russian)) return token.takeIf { tokenStart > 0 || reachesStart }
        if (token.any { it !in '0'..'9' } || tokenStart < 2 || before[tokenStart - 1] != ' ') return null
        var start = tokenStart - 1
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        if (start == 0 && !reachesStart) return null
        return before.subSequence(start, before.length).toString().takeIf { isCode(it, russian) }
    }

    fun completions(memory: PersonalWords, prefix: String, allowed: (String) -> Boolean): List<String> {
        if (prefix.length < 2) return emptyList()
        return memory.entries().asSequence().map { it.word }
            .filter { it.startsWith(prefix, ignoreCase = true) && allowed(it) }.take(2).toList()
    }

    private fun isCode(word: String, russian: Boolean): Boolean {
        if ('-' in word) return numberedLabel(word, russian, requireCapitals = false)
        if (word.length !in 2..9 || word.count { it in '0'..'9' } !in 1..3 ||
            word.count { isLetter(it, russian) } !in 1..6) return false
        val space = word.indexOf(' ')
        if (space >= 0 && (space == 0 || space == word.lastIndex || word.lastIndexOf(' ') != space ||
            !word.substring(0, space).all { isLetter(it, russian) && it.isUpperCase() } ||
            !word.substring(space + 1).all { it in '0'..'9' })) return false
        return word.all { isLetter(it, russian) || it in '0'..'9' || it == ' ' }
    }

    fun numberedLabel(word: String, russian: Boolean, requireCapitals: Boolean = true): Boolean {
        if (word.length !in 3..10) return false
        val number = word.indexOfFirst { it in '0'..'9' }
        if (number < 2 || word.length - number !in 1..3) return false
        val letters = word.take(number).removeSuffix("-")
        return letters.length in 2..6 && letters.all { isLetter(it, russian) && (!requireCapitals || it.isUpperCase()) } &&
            word.drop(number).all { it in '0'..'9' }
    }

    private fun isLetter(char: Char, russian: Boolean): Boolean {
        val lower = char.lowercaseChar()
        return if (russian) lower in 'а'..'я' || lower == 'ё' else lower in 'a'..'z'
    }
}
