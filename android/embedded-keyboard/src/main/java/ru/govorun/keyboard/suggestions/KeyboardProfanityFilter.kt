// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import java.util.Locale

/** Shared candidate policy used by tap typing, the swipe strip and autocorrection. */
internal class KeyboardProfanityFilter(words: Iterable<String>) {
    private val excluded = words.asSequence().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith('#') }.mapTo(HashSet(), ::key)

    constructor(assets: AssetManager) : this(buildList {
        for (path in listOf("suggestion-filter/ru.txt", "suggestion-filter/en.txt",
            "keyboard/russian-vulgar-forms.txt")) {
            assets.open(path).bufferedReader().useLines { lines ->
                addAll(lines)
            }
        }
    })

    fun allows(text: String): Boolean {
        val value = key(text)
        return value !in excluded && value.splitToSequence(' ', '-', '\t', '\n').none { it in excluded }
    }

    fun visible(text: String, enabled: Boolean, contextAllowsVulgar: Boolean = true): Boolean =
        (!enabled && contextAllowsVulgar) || allows(text)

    fun permitsReplacement(original: String, replacement: String, enabled: Boolean): Boolean =
        allows(replacement) || (!enabled && !allows(original))

    fun demoted(word: String, literal: String? = null): Boolean =
        !word.equals(literal, ignoreCase = true) && !allows(word)

    private companion object {
        fun key(word: String): String = word.lowercase(Locale.ROOT).replace('ё', 'е')
    }
}
