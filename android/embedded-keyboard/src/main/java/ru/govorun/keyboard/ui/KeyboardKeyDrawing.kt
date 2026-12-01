// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R

internal fun KeyboardSurface.drawKeyboardKeys(canvas: Canvas) {
    if (emoji) {
        val palette = Appearance.palette(context)
        emojiPanel.draw(canvas, palette, down)
        drawEmojiDrag(canvas, palette)
        return
        }
    val p = themePreview?.first ?: Appearance.palette(context)
    if (themePreview == null && keyboardTheme(context)?.gradientEnd(p.background) == null) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint.apply { color = p.background })
    }
    val borders = themePreview?.second ?: Appearance.prefs(context).getBoolean("borders", true)
    val showDigitHints = !numeric && !emoji && page == KeyboardPage.LETTERS && !numberRow && KeyboardDigitHints.enabled(Appearance.prefs(context))
    val fontUnit = keyFontSize(26f) / 26f
    keyTypeface = KeyboardTypography.typeface(context)
    paint.typeface = keyTypeface
    paint.fontFeatureSettings = "'tnum', 'lnum'"
    val letterSize = KeyboardTypography.letters(paint, keys, upper, keyFontSize(26f), d, KeyboardGeometry.landscape(resources))
    val digitRequested = if (page == KeyboardPage.LETTERS && !numeric && !emoji) letterSize else keyFontSize(if (page == KeyboardPage.NUMBER_PAD && !numeric) 28f else 26f)
    val digitSize = KeyboardTypography.digits(paint, keys, digitRequested, d)
    val preview = previewedLetter()
    val numberField = numericKeyboard == NumericKeyboard.NUMBER
    val pad = page == KeyboardPage.NUMBER_PAD && !numeric && !emoji
    val symbols = (page == KeyboardPage.SYMBOLS || page == KeyboardPage.MORE_SYMBOLS) && !numeric && !emoji
    val rail = operatorRail?.let { RectF(it).apply { inset(2.5f * d, 4 * d) } }
    if (rail != null) {
        paint.color = p.special
        canvas.drawRoundRect(rail, 6 * d, 6 * d, paint)
        val track = rail.height() - 14 * d
        val top = rail.top + 7 * d + (track / 3) * operatorScroll / 2
        paint.color = p.muted
        canvas.drawRect(rail.right - 3.5f * d, top, rail.right - 2.25f * d, top + track * 2 / 3, paint)
    }
    for (key in keys) {
        val bottom = key.rect.top >= letterBottom && !emoji && !numeric
        val bottomUtility = bottom && key.value in listOf(punctuation, ",", ".", "<", ">")
        val special = bottomUtility || (pad && key.value == "%") || (numberField && key.value == "-") || key.value in
            listOf("⇧", "⌫", "↵", "?123", "АБВ", "=\\<", "Пробел", "Недавние", "Категория")
        val pill = !numeric && (key.value in listOf("АБВ", "↵") || key.value == "?123" && bottom)
        val actionKey = key.value == "↵"
        val actionAccent = actionKey && down !== key
        val space = key.value == "Пробел"
        val symbolSpace = space && (pad || numberField)
        val r = RectF(key.rect).apply { inset(KeyboardGeometry.horizontalInset(d, resources, page == KeyboardPage.LETTERS && key.value.singleOrNull()?.isDigit() == true && key.rect.height() < rowHeight), KeyboardGeometry.verticalInset(d, resources)) }
        if (symbols && !bottom && numberRow) r.bottom = r.top + rowHeight
        if (pad && !bottom) r.bottom = key.rect.bottom - 1.5f * d
        if (key.operator && rail != null) {
            canvas.save()
            canvas.clipRect(rail)
        }
        if (!key.operator && (borders || down === key || pill || space || actionKey || ((pad || emoji) && special))) {
            paint.color = when {
                down === key && !swiping -> p.pressed
                actionAccent -> p.accent
                special && (!space || symbolSpace) -> p.special
                else -> p.key
            }
            val radius = if (pill || (!borders && space && !numeric)) rowHeight / 2 else 6 * d
            canvas.drawRoundRect(r, radius, radius, paint)
        }
        val label = when {
            symbolSpace -> "␣"
            numberField && key.value == "-" -> "−"
            space -> if (russian) "Русский" else "English"
            key.value == "АБВ" && !russian -> "ABC"
            upper && !symbols && !pad && key.value.length == 1 -> key.value.uppercase()
            else -> key.value
        }
        val emojiComma = bottom && page == KeyboardPage.LETTERS && key.value == "," && !emojiKey
        val icon = if (key.value == "↵") enterIcon else KeyboardIcons.resource(key.value, upper, capsLocked)
        if (icon != null) icons.draw(canvas, icon, r, if (actionAccent) p.onAccent else p.text, KeyboardIcons.KEY_SIZE * d)
        else {
            paint.color = when {
                key === preview -> Appearance.mix(p.text, p.pressed, .65f)
                space && !symbolSpace -> p.muted
                else -> p.text
            }
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = keyTypeface
            val x = r.centerX()
            val y = if (key.operator) key.labelY else r.centerY()
            if (key.value == "Цифры") {
                paint.typeface = keyTypeface
                paint.textSize = 12 * fontUnit
                canvas.drawText("1 2", x, y - .9f * d, paint)
                canvas.drawText("3 4", x, y + 12 * d, paint)
            } else {
                paint.textSize = when {
                    space && !symbolSpace -> 12.5f
                    key.operator || pad && key.value == "%" -> 18f
                    pad && label.singleOrNull()?.isDigit() == true -> 28f
                    label.length > 2 -> 17f
                    emoji -> 25f
                    else -> 26f
                } * fontUnit
                if (!emoji && !pad && !symbols && label.singleOrNull()?.isLetterOrDigit() == true) paint.textSize = letterSize
                paint.textSize = if (label.length == 1 && label[0] in '0'..'9') digitSize else KeyboardTypography.fit(paint, listOf(label), paint.textSize, r.width() - 4 * d, r.height() - 4 * d)
                val baseline = when {
                    emojiComma -> (r.centerY() + r.bottom) / 2f + KeyboardTypography.inkCenterOffset(paint, label)
                    bottomUtility && (label == "." || label == ",") -> y + KeyboardTypography.inkCenterOffset(paint, label)
                    else -> y + KeyboardTypography.baselineOffset(paint, label)
                }
                canvas.drawText(label, x, baseline, paint)
                if (emojiComma) {
                    val hint = RectF(r.left, r.top, r.right, r.centerY())
                    icons.draw(canvas, R.drawable.ic_keyboard_smiley, hint, p.text, minOf(11 * d, r.height() * .36f))
                }
            }
        }
        if (key.operator && rail != null) canvas.restore()
        if (showDigitHints) KeyboardDigitHints.digit(key.value, russian)?.let { digit ->
            paint.textSize = minOf(10.7f * fontUnit, letterSize * .46f, r.height() * .25f)
            paint.color = Appearance.mix(p.text, p.muted, .65f)
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = KeyboardDigitHints.typeface
            val inset = minOf(7.5f * d, key.rect.width() * .22f)
            canvas.drawText(digit, key.rect.right - inset,
                r.top + minOf(3.6f * d, r.height() * .09f) - paint.ascent() * .78f, paint)
            paint.typeface = keyTypeface
        }
    }
    if (overlayHost == null) {
        if (drawTrail(canvas)) postInvalidateOnAnimation()
        drawKeyPreview(canvas, 0f)
    }
}

internal fun KeyboardSurface.keyFontSize(size: Float) = KeyboardPreferences.fontPixels(
    size, d, resources, Appearance.prefs(context).getInt(KeyboardPreferences.FONT, 0)
)

private fun KeyboardSurface.previewedLetter(): KeyArea? =
    down?.takeIf { wordSwipeLayout && !privateField && !swiping && !held && isLetter(it) &&
        KeyboardPreferences.symbolHoldMs(Appearance.prefs(context)) > 0 }

internal data class ReleasedLetterPreview(val key: KeyArea, val label: String, val until: Long)

private const val PREVIEW_AFTER_RELEASE_MS = 75L

internal fun KeyboardSurface.keepShortTapPreview() {
    val key = previewedLetter() ?: return
    val until = SystemClock.uptimeMillis() + PREVIEW_AFTER_RELEASE_MS
    releasedPreview = ReleasedLetterPreview(key, if (upper) key.value.uppercase() else key.value, until)
    (overlayHost ?: this).postInvalidateDelayed(PREVIEW_AFTER_RELEASE_MS)
}

internal fun KeyboardSurface.drawKeyPreview(canvas: Canvas, topLimit: Float) {
    val released = releasedPreview?.takeIf { down == null && SystemClock.uptimeMillis() < it.until }
    val key = released?.key ?: previewedLetter() ?: return
    val radius = min(29 * resources.displayMetrics.density, width / 2f)
    val x = key.rect.centerX().coerceIn(radius, width - radius)
    val y = max(topLimit + radius, key.rect.top - radius - 2 * d)
    val palette = Appearance.palette(context)
    paint.color = palette.key
    canvas.drawCircle(x, y, radius, paint)
    paint.color = palette.text
    paint.textAlign = Paint.Align.CENTER
    paint.typeface = keyTypeface
    paint.textSize = keyFontSize(32f).coerceAtMost(radius * 1.55f)
    val label = released?.label ?: (if (upper) key.value.uppercase() else key.value)
    canvas.drawText(label, x, y + KeyboardTypography.baselineOffset(paint, label), paint)
    if (symbolVariants(key) != null) {
        paint.color = palette.muted
        for (offset in -1..1) canvas.drawCircle(x + offset * 3.4f * d, y + radius * .79f, d, paint)
    }
}

internal fun KeyboardSurface.drawTrail(canvas: Canvas): Boolean {
    if (!visualTrail.hasStroke || (!swiping && trace.isNotEmpty())) return false
    val p = Appearance.palette(context)
    val trailStyle = TrailStyle.from(Appearance.prefs(context).getString(TrailStyle.PREF, null))
    val trailColor = if (trailStyle != TrailStyle.SOFT) p.accent
        else Appearance.mix(p.accent, p.text, if (Color.luminance(p.background) < .5f) .55f else .43f)
    val saved = canvas.save(); canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
    return try { visualTrail.draw(canvas, trailColor, d, trailStyle) } finally { canvas.restoreToCount(saved) }
}
