// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

/** A dropped т yields a vowel followed by ься. Both the literal and the repaired form are checked. */
internal fun TypedLexicon.restoredInfinitiveId(surface: String): Int? {
    if (surface.length < 4 || !surface.endsWith("ься", ignoreCase = true) ||
        surface[surface.length - 4].lowercaseChar() !in "аеёиоуыэюя") return null
    if (id(surface) != null) return null
    return id(surface.dropLast(3) + "ться")
}
