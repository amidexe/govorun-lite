package ru.govorun.keyboard.ui

import android.content.res.AssetManager
import java.util.Locale

internal class KeyboardEmojiSearch(assets: AssetManager) {
    private data class Names(val label: String, val names: List<String>, val terms: List<String>)
    private val names = assets.open("keyboard/emoji-annotations.tsv").bufferedReader().useLines { lines ->
        lines.associate { line ->
            val (emoji, ru, en, ruTerms, enTerms) = line.split('\t', limit = 5)
            val names = listOf(ru, en).filter { it.isNotBlank() }
            val terms = (names + (ruTerms + "|" + enTerms).split('|')).map { normalize(it.trim()) }
                .filter { it.isNotEmpty() }.distinct()
            emoji to Names(ru.ifBlank { en.ifBlank { emoji } }, names.map(::normalize), terms)
        }
    }

    fun label(emoji: String) = names[emoji]?.label ?: emoji

    fun find(query: String, emoji: List<String>): List<String> {
        val text = normalize(query.trim())
        if (text.isEmpty()) return emoji
        val words = text.split(Regex("\\s+"))
        return emoji.mapNotNull { item ->
            val entry = names[item]
            val rank = when {
                normalize(item) == text -> 0
                entry == null -> return@mapNotNull null
                text in entry.names -> 1
                entry.terms.any { it.startsWith(text) } -> 2
                words.all { word -> entry.terms.any { word in it } } -> 3
                else -> return@mapNotNull null
            }
            item to rank
        }.sortedBy { it.second }.map { it.first }
    }

    private fun normalize(value: String) = value.lowercase(Locale.ROOT).replace('ё', 'е').replace("\uFE0F", "")
}
