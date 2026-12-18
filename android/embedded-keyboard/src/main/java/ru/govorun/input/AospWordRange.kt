/*
 * Copyright (C) 2012 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * See the License for the specific language governing permissions and limitations under it.
 *
 * Govorun adaptation of RichInputConnection.getWordRangeAtCursor: scan the bounded text
 * before the caret by code point; RU/EN word characters replace script/resource dependencies.
 */
package ru.govorun.input

object AospWordRange {
    class Range internal constructor(
        @JvmField val word: String,
        @JvmField val start: Int,
        @JvmField val end: Int,
        @JvmField val cursor: Int,
    )

    /** Whole word touching a collapsed caret, including the portion after it. */
    @JvmStatic
    fun atCursor(text: CharSequence, cursor: Int, selectionEnd: Int, offset: Int, limit: Int,
        keepTrailingHyphen: Boolean = false, includeShortDash: Boolean = false): Range? {
        if (offset < 0 || cursor != selectionEnd || cursor !in 0..text.length) return null
        var start = wordStart(text, cursor, includeShortDash)
        var end = cursor
        while (end < text.length) {
            val cp = Character.codePointAt(text, end)
            if (!isWordPart(cp, includeShortDash)) break
            end += Character.charCount(cp)
        }
        if ((start == 0 && offset > 0 && cursor >= limit) || (end == text.length && text.length - cursor >= limit)) return null
        start = skipToLetter(text, start, end)
        while (end > start) {
            val cp = Character.codePointBefore(text, end)
            if (!isConnector(cp, includeShortDash)) break
            if (keepTrailingHyphen && end == cursor && (cp == '-'.code || cp == '–'.code)) break
            end -= Character.charCount(cp)
        }
        if (cursor !in start..end || start == end) return null
        return Range(text.subSequence(start, end).toString(), offset + start, offset + end, offset + cursor)
    }

    @JvmStatic
    fun beforeCursor(before: CharSequence, cursor: Int, lookback: Int): String? {
        val start = wordStart(before, before.length)
        if (start == 0 && before.length >= lookback && cursor > before.length) return null
        return before.subSequence(skipToLetter(before, start, before.length), before.length).toString()
    }

    private fun wordStart(text: CharSequence, cursor: Int, includeShortDash: Boolean = false): Int {
        var start = cursor
        while (start > 0) {
            val cp = Character.codePointBefore(text, start)
            if (!isWordPart(cp, includeShortDash)) break
            start -= Character.charCount(cp)
        }
        return start
    }

    private fun skipToLetter(text: CharSequence, from: Int, end: Int): Int {
        var start = from
        while (start < end) {
            val cp = Character.codePointAt(text, start)
            if (Character.isLetter(cp)) break
            start += Character.charCount(cp)
        }
        return start
    }

    private fun isConnector(cp: Int, includeShortDash: Boolean) =
        cp == 0x27 || cp == 0x2019 || cp == '-'.code || includeShortDash && cp == '–'.code

    private fun isWordPart(cp: Int, includeShortDash: Boolean): Boolean {
        val type = Character.getType(cp)
        return Character.isLetter(cp) || type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() || isConnector(cp, includeShortDash)
    }
}
