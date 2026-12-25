// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

/** Content language, independent of the Android UI locale. Persist tags, never ordinals.
 * Each feature explicitly opts in to the languages it can actually handle. */
enum class GovorunLanguage(val tag: String, val nameRu: String) {
    RUSSIAN("ru", "Русский"),
    ENGLISH("en", "Английский"),
}

/** Order of the globe key. Only layouts with a renderer and an Android subtype belong here. */
internal enum class KeyboardLayout(val language: GovorunLanguage) {
    RUSSIAN(GovorunLanguage.RUSSIAN),
    ENGLISH(GovorunLanguage.ENGLISH);

    val tag get() = language.tag
    fun next() = entries[(ordinal + 1) % entries.size]

    // Adapter for the two existing key geometries. A new layout must choose its own geometry.
    val russian: Boolean get() = when (this) {
        RUSSIAN -> true
        ENGLISH -> false
    }

    companion object {
        const val PREFERENCE = "language"
        fun fromTag(tag: String?): KeyboardLayout? {
            val base = tag?.substringBefore('-')?.substringBefore('_') ?: return null
            return entries.firstOrNull { it.tag.equals(base, ignoreCase = true) }
        }
        fun saved(tag: String?) = fromTag(tag) ?: RUSSIAN
    }
}
