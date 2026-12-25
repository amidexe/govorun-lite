// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

/** Recognize a few frequent abbreviations where a dot is followed by lowercase text. */
internal object RussianAbbreviations {
    const val LOOKBACK = 32
    private val openForms = listOf("т. е.", "т. к.", "т. н.", "т. ч.", "см.")
    private val closingForms = listOf("т. д.", "т. п.")

    fun endsAbbreviation(before: CharSequence): Boolean =
        openForms.any { before.suffixStart(it) >= 0 } || closingForms.any { before.suffixStart(it) >= 0 }

    fun inside(before: CharSequence): Boolean {
        val start = before.suffixStart("т.", allowInitialCapital = false)
        // After a quantity, «т.» can be the last word of the sentence.
        return start >= 0 && before.subSequence(0, start).lastOrNull { !it.isHorizontalSpace() }?.isDigit() != true
    }

    fun keepsLowercase(before: CharSequence): Boolean =
        inside(before) || openForms.any { before.suffixStart(it) >= 0 }

    private fun Char.isHorizontalSpace() = this == ' ' || this == '\t' || this == '\u00a0' || this == '\u202f'

    private fun CharSequence.suffixStart(pattern: String, allowInitialCapital: Boolean = true): Int {
        var cursor = length
        while (cursor > 0 && this[cursor - 1].isHorizontalSpace()) cursor--
        if (getOrNull(cursor - 1) != '.') return -1
        for (index in pattern.indices.reversed()) {
            val expected = pattern[index]
            if (expected == ' ') {
                while (cursor > 0 && this[cursor - 1].isHorizontalSpace()) cursor--
                continue
            }
            if (cursor == 0) return -1
            val actual = this[--cursor]
            if (actual != expected && !(index == 0 && allowInitialCapital && actual.lowercaseChar() == expected)) return -1
        }
        val left = getOrNull(cursor - 1)
        return if (left == null || !left.isLetterOrDigit() && left !in "./@_-'’\\") cursor else -1
    }
}
