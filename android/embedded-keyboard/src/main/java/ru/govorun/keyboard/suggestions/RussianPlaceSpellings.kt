// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import java.io.InputStream

/** Attested city names with unambiguous spelling variants. */
internal class RussianPlaceSpellings private constructor(private val names: Map<String, String>) {
    private val droppedLetters = buildMap<String, String> {
        val ambiguous = mutableSetOf<String>()
        val cities = names.values.toSet()
        val canonical = cities.mapTo(mutableSetOf(), TypedLexicon::key)
        for (city in cities) {
            val word = TypedLexicon.key(city)
            if (word.length < 7) continue
            for (index in 1 until word.lastIndex) {
                val raw = word.removeRange(index, index + 1)
                val other = this[raw] ?: names[raw]
                if (other != null && other != city) ambiguous.add(raw)
                put(raw, city)
            }
        }
        ambiguous.forEach(::remove)
        canonical.forEach(::remove)
    }

    operator fun get(raw: String): String? = names[raw]
    fun missingLetter(raw: String): String? = droppedLetters[raw]

    companion object {
        fun load(input: InputStream): RussianPlaceSpellings = input.bufferedReader().useLines { lines ->
            val names = buildMap {
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    require(tab in 5..14 && line.length == 2 * tab + 1 && size < 4000) { "Russian place spelling row" }
                    val raw = line.substring(0, tab)
                    val city = line.substring(tab + 1)
                    require(raw.all { it in 'а'..'я' } && (city.first() in 'А'..'Я' || city.first() == 'Ё') &&
                        city.drop(1).all { it in 'а'..'я' || it == 'ё' } && raw != TypedLexicon.key(city)) {
                        "Russian place spelling"
                    }
                    require(put(raw, city) == null) { "Duplicate Russian place spelling" }
                }
            }
            require(names.isNotEmpty()) { "Empty Russian place spellings" }
            RussianPlaceSpellings(names)
        }
    }
}
