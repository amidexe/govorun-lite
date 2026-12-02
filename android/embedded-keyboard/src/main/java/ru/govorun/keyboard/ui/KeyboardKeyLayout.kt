// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.*

internal fun KeyboardSurface.layoutKeys() {
    keys.clear(); operatorRail = null
    val w = width.toFloat(); if (w <= 0) return
    var y = KeyboardGeometry.firstRowInset(d, resources)
    fun row(values: List<String>, weights: List<Float> = values.map { 1f }, side: Float = 0f,
            height: Float = rowHeight, leading: Float = side) {
        val edge = KeyboardGeometry.rowEdge(d, resources, values.size == 10 && values.first() == "1" && height < rowHeight)
        val unit = (w - 2 * edge) / (weights.sum() + leading + side)
        var x = edge + leading * unit
        values.forEachIndexed { i, s ->
            val right = if (i == values.lastIndex) w-edge-side*unit else x + unit * weights[i]
            keys.add(KeyArea(s, RectF(x, y, right, y + height))); x = right
        }; y += height
    }
    if (compact) { invalidate();return }
    if (emoji) {
        emojiPanel.layout(keys, w, height.toFloat(), d, keyFontSize(14f), KeyboardTypography.typeface(context))
        invalidate(); return
    }

    val rowHeights = typingRows
    val numberHeight = if (numberRow) KeyboardGeometry.numberHeight(rowHeight, resources) else 0f
    val mainRowsHeight = rowHeights.letterHeight + numberHeight
    val numericRows = when (numericKeyboard) {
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
        val numericRowHeight = (mainRowsHeight + rowHeights.bottom) / numericRows.size
        for (values in numericRows) row(values, height = numericRowHeight)
        invalidate()
        return
    }
    val bottomTop = y + mainRowsHeight
    val symbolHeight = mainRowsHeight / 3
    fun chars(value: String) = value.map { it.toString() }
    when (page) {
        KeyboardPage.LETTERS -> {
            if (numberRow) row(chars("1234567890"), weights = KeyboardGeometry.numberWeights(resources), height = numberHeight)
            letterTop = y
            val rows = if (russian) listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
                else listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            row(chars(rows[0]), height = rowHeights.first)
            row(chars(rows[1]), side = if (russian) 0f else .5f, height = rowHeights.second)
            val outer = if (russian) 1.3f else 1.5f
            row(listOf("⇧") + chars(rows[2]) + "⌫", listOf(outer) + rows[2].map { 1f } + outer, height = rowHeights.third)
            if (russian) {
                val delete = keys.last().rect
                val boundary = floor(delete.left)
                keys[keys.lastIndex - 1].rect.right = boundary
                delete.left = boundary
            }
        }
        KeyboardPage.SYMBOLS, KeyboardPage.MORE_SYMBOLS -> {
            val more = page == KeyboardPage.MORE_SYMBOLS
            val first = if (more) "~`|•√π÷×§∆" else "1234567890"
            val second = when {
                more && russian -> "£€\$¢^°={}\\"
                more -> "£¢€¥^°={}\\"
                russian -> "@#₽_&-+()/"
                else -> "@#\$_&-+()/"
            }
            val third = if (more) "%©®™✓[]" else "*\"':;!?"
            row(chars(first), height = symbolHeight)
            row(chars(second), height = symbolHeight)
            row(listOf(if (more) "?123" else "=\\<") + chars(third) + "⌫",
                listOf(1.5f) + third.map { 1f } + 1.5f, height = symbolHeight)
        }
        KeyboardPage.NUMBER_PAD -> {
            val edge = 2 * d
            operatorRail = RectF(edge, y, edge + (w - 2 * edge) * .15f, bottomTop)
            val weights = listOf(7f / 3, 7f / 3, 7f / 3, 1.5f)
            row(chars("123%"), weights, height = symbolHeight, leading = 1.5f)
            row(chars("456") + "Пробел", weights, height = symbolHeight, leading = 1.5f)
            row(chars("789") + "⌫", weights, height = symbolHeight, leading = 1.5f)
            updateOperators()
        }
    }
    y = bottomTop
    letterBottom = y
    val bottom = when (page) {
        KeyboardPage.LETTERS -> listOf("?123", punctuation, if (emojiKey) "Эмодзи" else "Язык", "Пробел", ".", "↵")
        KeyboardPage.SYMBOLS -> listOf("АБВ", ",", "Цифры", "Пробел", ".", "↵")
        KeyboardPage.MORE_SYMBOLS -> listOf("АБВ", "<", "Цифры", "Пробел", ">", "↵")
        KeyboardPage.NUMBER_PAD -> listOf("АБВ", ",", "!?#", "0", "=", ".", "↵")
    }
    val bottomWeights = if (page == KeyboardPage.NUMBER_PAD) listOf(1.5f, 1f, 4f / 3, 7f / 3, 4f / 3, 1f, 1.5f)
        else listOf(1.5f, 1f, 1f, 4f, 1f, 1.5f)
    row(bottom, bottomWeights, height = rowHeights.bottom)
    invalidate()
}

internal fun KeyboardSurface.updateOperators() {
    val rail = operatorRail ?: return
    keys.removeAll { it.operator }
    val step = rail.height() / 4
    operators.forEachIndexed { index, label ->
        val top = rail.top + (index - operatorScroll) * step
        val hit = RectF(rail.left, top, rail.right, top + step)
        if (hit.intersect(rail)) keys.add(KeyArea(label, hit, operator = true, labelY = top + step / 2))
    }
}

internal fun KeyboardSurface.letterCenters(): Map<Char, Pair<Float, Float>> {
    if (page != KeyboardPage.LETTERS || emoji || numeric) return emptyMap()
    return keys.filter { it.value.length == 1 && it.value[0] in swipeAlphabet }
        .associate { it.value[0] to Pair(it.rect.centerX() / width, (it.rect.centerY() - letterTop) / (letterBottom - letterTop)) }
}

internal fun KeyboardSurface.normalizedLetterBounds(): Map<Char,FloatArray> {
    if (width <= 0 || letterBottom <= letterTop || page != KeyboardPage.LETTERS || emoji || numeric) return emptyMap()
    val h=letterBottom-letterTop
    return keys.filter { it.value.length==1 && it.value[0] in swipeAlphabet }
        .associate { it.value[0] to floatArrayOf(it.rect.left/width,(it.rect.top-letterTop)/h,it.rect.right/width,(it.rect.bottom-letterTop)/h) }
}

internal fun KeyboardSurface.normalized(x: Float, y: Float, time: Long) = TracePoint((x / width).toDouble(),
    ((y - letterTop) / (letterBottom - letterTop).coerceAtLeast(1f)).toDouble(), time.toDouble())
