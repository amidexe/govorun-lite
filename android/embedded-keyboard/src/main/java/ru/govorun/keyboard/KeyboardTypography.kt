// SPDX-License-Identifier: MIT
package ru.govorun.keyboard

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Rect
import kotlin.math.min
import ru.govorun.keyboard.ui.digitLabel

/** Uniform key label sizing; never condense individual glyphs. */
object KeyboardTypography {
    const val PANEL_LABEL_SP = 14f
    const val WEIGHT = "keyboard_font_weight"
    val weights = listOf(400, 500, 600)
    private val faces = mutableMapOf<Int, Typeface>()
    fun weight(context: Context) = Appearance.prefs(context).getInt(WEIGHT, 400).takeIf { it in weights } ?: 400
    fun weightLabel(weight: Int) = when (weight) { 500 -> "Среднее"; 600 -> "Полужирное"; else -> "Обычное" }

    fun interfaceTypeface(context: Context): Typeface =
        (context.applicationContext as? EmbeddedVoiceProvider)?.keyboardStatusTypeface(context) ?: Typeface.DEFAULT

    @Synchronized fun typeface(context: Context): Typeface {
        val selected = weight(context)
        return faces.getOrPut(selected) { Typeface.create(Typeface.DEFAULT, selected, false) }
    }

    /** A shared baseline per letter case; accents and descenders retain their natural position. */
    fun baselineOffset(paint: Paint, label: String): Float {
        val reference = when {
            label.length == 1 && label[0] in '0'..'9' -> "0"
            label.any(Char::isLetter) && label.none { it.isUpperCase() || it.isDigit() } -> "x"
            label.any(Char::isLetterOrDigit) -> "H"
            else -> return -(paint.ascent() + paint.descent()) / 2f
        }
        return inkCenterOffset(paint, reference)
    }

    fun inkCenterOffset(paint: Paint, label: String): Float {
        val ink = Rect()
        paint.getTextBounds(label, 0, label.length, ink)
        return -(ink.top + ink.bottom) / 2f
    }

    fun fit(paint: Paint, labels: List<String>, requested: Float, width: Float, height: Float): Float {
        if (labels.isEmpty()) return requested
        paint.textSize = requested
        val widest = labels.maxOf { paint.measureText(it) }.coerceAtLeast(1f)
        val metrics = paint.fontMetrics
        val tallest = (metrics.descent - metrics.ascent).coerceAtLeast(1f)
        return requested * min(1f, min(width.coerceAtLeast(1f) / widest, height.coerceAtLeast(1f) / tallest))
    }

    /** One lining/tabular size for the entire digit grid, including narrow keys and large text. */
    fun digits(paint: Paint, keys: List<KeyArea>, requested: Float, unit: Float): Float {
        val labels = ArrayList<String>(10)
        var width = Float.MAX_VALUE
        var height = Float.MAX_VALUE
        for (key in keys) {
            val label = key.value.digitLabel() ?: continue
            labels.add(label)
            width = minOf(width, key.rect.width())
            height = minOf(height, key.rect.height())
        }
        return fit(paint, labels, requested, width - 4f * unit, height - 4f * unit)
    }

    fun letters(paint: Paint, keys: List<KeyArea>, upper: Boolean, requested: Float, unit: Float,
        landscape: Boolean = false, referenceRowHeight: Float? = null): Float {
        val letters = keys.filter { it.value.singleOrNull()?.isLetter() == true }
        if (letters.isEmpty()) return requested
        val height = referenceRowHeight ?: letters.minOf { it.rect.height() }
        // The key face has a 2.5-unit inset on either side. Leave room inside it for large labels.
        return fit(paint, letters.map { if (upper) it.value.uppercase() else it.value }, requested,
            letters.minOf { it.rect.width() } - 6f * unit,
            height - (if (landscape) 7f else 12f) * unit)
    }
}
