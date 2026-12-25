// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.*

internal class BottomRow(val keys: List<String>, val weights: List<Float> = listOf(1.5f, 1f, 1f, 4f, 1f, 1.5f))

internal fun letterBottomRow(
    utility: String?, swapped: Boolean, punctuation: String, tablet: Boolean, russian: Boolean,
): BottomRow = when {
    tablet && utility != null -> BottomRow(
        listOf("?123", if (swapped) punctuation else utility, "Пробел", TABLET_CURSOR_LEFT, TABLET_CURSOR_RIGHT, "?123"),
        listOf(1.5f, 1.5f, if (russian) 8.2f else 6.2f, 1f, 1f, 1.2f),
    )
    tablet -> BottomRow(
        listOf("?123", TABLET_CURSOR_LEFT, "Пробел", TABLET_CURSOR_RIGHT, "?123"),
        listOf(1.5f, 1f, if (russian) 9.4f else 7.4f, 1f, 1.5f),
    )
    utility == null -> BottomRow(
        listOf("?123", punctuation, "Пробел", ".", "↵"),
        listOf(1.5f, 1f, 5f, 1f, 1.5f),
    )
    swapped -> BottomRow(listOf("?123", utility, punctuation, "Пробел", ".", "↵"))
    else -> BottomRow(listOf("?123", punctuation, utility, "Пробел", ".", "↵"))
}

// Eight equal columns. The three number columns each span two, including zero.
internal object NumberPad {
    val extraOperators = listOf("(", ")", "<", ">", "≈", "≠", "%", "‰")
    val rows = listOf(
        listOf("+", "1", "2", "3", "-"),
        listOf("*", "4", "5", "6", "Пробел"),
        listOf("/", "7", "8", "9", "⌫"),
    )
    val weights = listOf(1f, 2f, 2f, 2f, 1f)
    val bottom = BottomRow(listOf("АБВ", "!?#", ",", "0", ".", "=", "↵"),
        listOf(1f, 1f, 1f, 2f, 1f, 1f, 1f))
}

internal fun extraSymbols(more: Boolean, russian: Boolean) = when {
    !more -> "\\<>«»{}[]="
    russian -> "&#₽%_\"'()/"
    else -> "&#\$%_\"'()/"
}

// Include each modifier in the same grid as the two rows above it.
internal fun bottomLetterWeights(letters: Int, russian: Boolean, split: Boolean): List<Float> {
    val modifier = when {
        split -> 1f
        !russian -> 1.5f
        else -> 1.3f
    }
    return List(letters + 2) { if (it == 0 || it == letters + 1) modifier else 1f }
}

internal fun KeyboardSurface.layoutKeys() {
    keys.clear()
    centeredBottomGap = 0
    splitWing = 0f
    val w = width.toFloat(); if (w <= 0) return
    val page = visiblePage
    val russian = visibleRussian
    val density = resources.displayMetrics.density
    val wing = if (floatingKeys) 0f else splitWingWidth(w, density)
    if (wing > 0f && splitState() == true) splitWing = wing
    val duplicate = splitWing > 0f && Appearance.prefs(context)
        .getBoolean(KeyboardPreferences.SPLIT_DUPLICATES, true)
    var y = firstRowInset
    fun row(values: List<String>, weights: List<Float> = values.map { 1f }, side: Float = 0f,
            height: Float = rowHeight, letters: Boolean = false, digits: Boolean = false) {
        val edge = KeyboardGeometry.rowEdge(d, resources, digits && height < rowHeight)
        if (splitWing > 0f) {
            fun group(start: Int, end: Int, left: Float, right: Float) {
                val pitch = (right - left) / (start until end).sumOf { weights[it].toDouble() }.toFloat()
                var x = left
                for (i in start until end) {
                    val next = if (i == end - 1) right else x + weights[i] * pitch
                    keys.add(KeyArea(values[i], RectF(x, y, next, y + height)))
                    x = next
                }
            }
            group(0, splitIndex(values.size, false, letters, duplicate), edge, splitWing)
            if (values.size > 1) group(splitIndex(values.size, true, letters, duplicate), values.size, w - splitWing, w - edge)
            y += height
            return
        }
        val unit = (w - 2 * edge) / (weights.sum() + 2 * side)
        var x = edge + side * unit
        values.forEachIndexed { i, s ->
            val right = if (i == values.lastIndex) w-edge-side*unit else x + unit * weights[i]
            keys.add(KeyArea(s, RectF(x, y, right, y + height))); x = right
        }; y += height
    }
    if (compact) { invalidate();return }
    if (emoji) {
        emojiPanel.layout(keys, w, height.toFloat(), emojiToolbarHeight.toFloat(), searchResultsHeight.toFloat(),
            d, keyFontSize(14f), KeyboardTypography.typeface(context), emojiDrag, russian)
        if (!emojiSearching) { invalidate(); return }
        y += emojiToolbarHeight + searchResultsHeight
    }

    val mainRowsHeight = 3f * rowHeight + extraHeight
    val field = numericKeyboard
    if (field != null && splitWing > 0f) {
        layoutSplitField(field, y, mainRowsHeight + bottomRowHeight)
        invalidate()
        return
    }
    val numericRows = when (field) {
        NumericKeyboard.NUMBER -> listOf(
            listOf("1", "2", "3", "-"),
            listOf("4", "5", "6", "Пробел"),
            listOf("7", "8", "9", "⌫"),
            listOf(",", "0", ".", "↵"),
        )
        NumericKeyboard.PHONE_OR_DATETIME -> listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("+", "0", "."),
            listOf("АБВ", "⌫", "↵"),
        )
        null -> null
    }
    if (numericRows != null) {
        val numericRowHeight = (mainRowsHeight + bottomRowHeight) / numericRows.size
        for (values in numericRows) row(values, height = numericRowHeight)
        invalidate()
        return
    }
    val bottomTop = y + mainRowsHeight
    val expanded = extraHeight > 0f
    val tabletLetters = !floatingKeys && splitWing == 0f && page == KeyboardPage.LETTERS && KeyboardGeometry.tabletLetterLayout(resources)
    fun chars(value: String) = value.map { it.toString() }
    fun tabletRow(first: String, middle: List<String>, last: String, left: Float, right: Float, height: Float = rowHeight) {
        row(listOf(first) + middle + last, listOf(left) + List(middle.size) { 1f } + right, height = height)
    }
    fun digits(values: List<String> = chars("1234567890")) = row(values,
        weights = if (splitWing > 0f) List(10) { 1f } else KeyboardGeometry.numberWeights(resources),
        height = extraHeight, digits = true)
    val bottom = when (page) {
        KeyboardPage.LETTERS -> {
            val utility = if (emojiSearching) "Язык" else utilityKey.key
            val swapped = Appearance.prefs(context).getBoolean(KeyboardPreferences.SWAP_COMMA_AND_UTILITY, false)
            val rows = if (russian) listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
                else listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val custom = visibleSymbolRow
            val digitRow = numberRow || custom?.includesDigits == true
            val top = custom?.keys ?: if (digitRow) chars("1234567890") else emptyList()
            if (tabletLetters && digitRow) {
                val suffix = if (russian) chars("-=").filterNot { LITERAL_KEY + it in top } else emptyList()
                tabletRow(if (russian) "ё" else "`", top + suffix, "⌫", 1.2f, 1.2f, extraHeight)
            } else if (digitRow && top.size == 10) digits(top)
            else if (top.isNotEmpty()) row(top, height = extraHeight, digits = digitRow)
            if (tabletLetters) {
                letterTop = y
                val firstLetters = if (russian) rows[0] + "ъ" else rows[0]
                tabletRow(TABLET_TAB, chars(firstLetters), if (digitRow) "\\" else "⌫", 1.2f, 1.2f)
                tabletRow(TABLET_CAPS_LOCK, chars(rows[1]), "↵", 1.4f, 2f)
                val comma = if (swapped && utility != null) utility else punctuation
                tabletRow("⇧", chars(rows[2]) + listOf(comma, "."), "⇧", 2f, 1.4f)
            } else {
                letterTop = y
                row(chars(rows[0]), letters = true)
                row(chars(rows[1]), side = if (russian) 0f else .5f, letters = true)
                row(listOf("⇧") + chars(rows[2]) + "⌫",
                    bottomLetterWeights(rows[2].length, russian, splitWing > 0f), letters = true)
                if (russian && splitWing == 0f) {
                    val delete = keys.last().rect
                    val boundary = floor(delete.left)
                    keys[keys.lastIndex - 1].rect.right = boundary
                    delete.left = boundary
                }
            }
            letterBottomRow(utility, swapped, punctuation, tabletLetters, russian)
        }
        KeyboardPage.SYMBOLS, KeyboardPage.MORE_SYMBOLS -> {
            val more = page == KeyboardPage.MORE_SYMBOLS
            val second = when {
                more -> "×÷^√∆-+<>="
                russian -> "&#₽%_-+()/"
                else -> "&#\$%_-+()/"
            }
            val third = if (more) "α°•|{}[]" else "@*\"':;!?"
            if (expanded) {
                digits()
                row(chars(extraSymbols(more, russian)))
            } else row(chars("1234567890"))
            row(chars(second))
            row(listOf(if (more) "?123" else "=\\<") + chars(third) + "⌫",
                if (splitWing > 0f) List(10) { 1f } else listOf(1.5f) + third.map { 1f } + 1.5f)
            BottomRow(listOf("АБВ", "Цифры", ",", "Пробел", ".", "↵"))
        }
        KeyboardPage.NUMBER_PAD -> if (wing > 0f) {
            if (expanded) row(WideNumberPad.extraOperators, height = extraHeight)
            val weights = if (splitWing > 0f) WideNumberPad.splitWeights else WideNumberPad.weights
            for (values in WideNumberPad.rows) row(values, weights)
            if (splitWing > 0f) WideNumberPad.splitBottom else WideNumberPad.bottom
        } else {
            if (expanded) row(NumberPad.extraOperators, height = extraHeight)
            for (values in NumberPad.rows) row(values, NumberPad.weights)
            NumberPad.bottom
        }
    }
    y = bottomTop
    letterBottom = y
    val hiddenUtility = page == KeyboardPage.LETTERS && !tabletLetters &&
        utilityKey == KeyboardUtilityKey.HIDDEN && !emojiSearching
    val gap = if (hiddenUtility) (KeyboardGeometry.horizontalInset(d, resources, false) * 2).roundToInt() else 0
    if (splitWing > 0f) {
        // Keep one continuous trackpad. Place the controls within thumb reach.
        val edge = KeyboardGeometry.rowEdge(d, resources, false)
        val pitch = (splitWing - edge) / if (page == KeyboardPage.NUMBER_PAD) 4f else 6f
        val space = bottom.keys.indexOf("Пробел")
        val spaceEnd = w - edge - pitch * bottom.weights.drop(space + 1).sum()
        var x = edge
        bottom.keys.forEachIndexed { index, value ->
            val next = when (index) {
                space -> spaceEnd
                bottom.keys.lastIndex -> w - edge
                else -> x + pitch * bottom.weights[index]
            }
            keys.add(KeyArea(value, RectF(x, y, next, y + bottomRowHeight)))
            x = next
        }
    } else if (gap > 0 && width > 11 * gap) {
        centeredBottomGap = gap
        val edges = KeyboardGeometry.centeredBottomEdges(width, centeredBottomGap, bottomFaceHeight,
            KeyboardGeometry.landscape(resources))
        bottom.keys.forEachIndexed { index, value ->
            keys.add(KeyArea(value, RectF(edges[index], y, edges[index + 1], y + bottomRowHeight)))
        }
    } else {
        row(bottom.keys, bottom.weights, height = bottomRowHeight)
    }
    invalidate()
}

internal fun KeyboardSurface.letterCenters(): Map<Char, Pair<Float, Float>> {
    if (page != KeyboardPage.LETTERS || emoji || numeric) return emptyMap()
    return keys.filter { it.value.length == 1 && it.value[0] in swipeAlphabet }
        .associate { it.value[0] to Pair(it.rect.centerX() / width, (it.rect.centerY() - letterTop) / (letterBottom - letterTop)) }
}

internal fun KeyboardSurface.normalizedLetterBounds(points: List<TracePoint>): Map<Char,FloatArray> {
    if (width <= 0 || letterBottom <= letterTop || page != KeyboardPage.LETTERS || emoji || numeric) return emptyMap()
    val h=letterBottom-letterTop
    val result = mutableMapOf<Char, FloatArray>()
    for (key in keys) {
        val letter = key.value.singleOrNull() ?: continue
        if (letter !in swipeAlphabet) continue
        val rect = key.rect
        val bounds = floatArrayOf(rect.left/width, (rect.top-letterTop)/h, rect.right/width, (rect.bottom-letterTop)/h)
        val previous = result[letter]
        if (previous == null || distanceToKey(points, bounds) < distanceToKey(points, previous)) result[letter] = bounds
    }
    return result
}

internal fun KeyboardSurface.normalized(x: Float, y: Float, time: Long) = TracePoint((x / width).toDouble(),
    ((y - letterTop) / (letterBottom - letterTop).coerceAtLeast(1f)).toDouble(), time.toDouble())

internal fun KeyboardSurface.keyAccessibilityLabel(value: String): CharSequence = if (emoji) emojiPanel.description(value) else when (value) {
    "⇧" -> "Регистр"
    TABLET_TAB -> "Табуляция"
    TABLET_CAPS_LOCK -> "Caps Lock"
    TABLET_CURSOR_LEFT -> "Курсор влево"
    TABLET_CURSOR_RIGHT -> "Курсор вправо"
    "⌫" -> "Удалить"
    "↵" -> enterAction.label
    "?123" -> "Цифры и символы"
    "АБВ", "ABC" -> "Буквы"
    else -> if (upper && !isSymbolPage && value.singleOrNull()?.isLetter() == true) value.uppercase()
        else value.removePrefix(LITERAL_KEY)
}
