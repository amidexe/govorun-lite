// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R

private const val MAX_MANUAL_SYMBOL_SCALE = 1.15f
private const val KEY_SHADOW_COLOR = 0x48000000

internal fun KeyboardSurface.drawKeyboardKeys(canvas: Canvas) {
    if (emoji) {
        val palette = Appearance.palette(context)
        emojiPanel.draw(canvas, palette, down, emojiSearchOffset, emojiDrag)
        drawEmojiDrag(canvas, palette)
        if (!emojiSearching) return
    }
    val page = visiblePage
    val upper = visibleUpper
    val russian = visibleRussian
    val keys = if (emojiSearching) keys.subList(emojiPanel.keyCount, keys.size) else keys
    val p = themePreview?.palette ?: Appearance.palette(context)
    if (!emojiSearching && themePreview == null && keyboardTheme(context)?.gradientEnd(p.background) == null) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint.apply { color = p.background })
    }
    val prefs = Appearance.prefs(context)
    val borders = themePreview?.contours ?: prefs.getBoolean("borders", true)
    val keyDepth = borders && (themePreview?.keyDepth ?: prefs.getBoolean(KeyboardPreferences.KEY_DEPTH, false))
    val showLanguageOnSpace = supportsSpaceLanguageSwipe("Пробел") && KeyboardPreferences.spaceGesturesEnabled(prefs)
    val showKeyHints = !numeric && KeyboardPreferences.symbolHoldMs(prefs) > 0
    val holdDigits = showKeyHints && page == KeyboardPage.LETTERS && letterHoldDigits(prefs)
    val showSymbolHints = showKeyHints && KeyboardPreferences.symbolHints(prefs)
    val baseLetterSize = keyFontSize(24f, scale = 1f)
    val keyInk = Appearance.mix(p.text, p.key, .05f)
    val fontUnit = keyFontSize(26f, maximumManualScale = MAX_MANUAL_SYMBOL_SCALE) / 26f
    val hintUnit = keyFontSize(26f, maximumManualScale = 1f) / 26f
    keyTypeface = KeyboardTypography.typeface(context)
    paint.typeface = keyTypeface
    paint.fontFeatureSettings = "'tnum', 'lnum'"
    val compactRows = KeyboardGeometry.compactRows(resources)
    val letterSize = if (KeyboardPreferences.height(prefs, KeyboardGeometry.landscape(resources)) != KeyboardHeight.DEFAULT && page == KeyboardPage.LETTERS && !numeric) {
        // Scale the text as it appears at 100%, after it has fitted the key width.
        KeyboardTypography.letters(paint, keys, upper, baseLetterSize, d, compactRows, baseGrid.letterPitch) * keyLabelScale
    } else {
        KeyboardTypography.letters(paint, keys, upper, baseLetterSize * keyLabelScale, d, compactRows)
    }
    val digitRequested = keyFontSize(
        if (page == KeyboardPage.NUMBER_PAD && !numeric) 28f else 26f,
        maximumManualScale = MAX_MANUAL_SYMBOL_SCALE,
    )
    val digitSize = KeyboardTypography.digits(paint, keys, digitRequested, d)
    val cornerRadius = KeyboardGeometry.keyCornerRadius(resources)
    val tabletRows = KeyboardGeometry.tabletRows(resources)
    val tabletLetters = page == KeyboardPage.LETTERS && KeyboardGeometry.tabletLetterLayout(resources)
    val preview = previewedLetter()
    val numberField = numericKeyboard == NumericKeyboard.NUMBER
    val pad = page == KeyboardPage.NUMBER_PAD && !numeric
    val symbols = (page == KeyboardPage.SYMBOLS || page == KeyboardPage.MORE_SYMBOLS) && !numeric
    val hintInk = Rect()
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
        val bottom = key.rect.top >= letterBottom && !numeric
        val bottomUtility = bottom && key.value in listOf(punctuation, ",", ".", "<", ">")
        val special = bottomUtility || (pad && key.value == "%") || (numberField && key.value == "-") || key.value in
            listOf("⇧", "⌫", "↵", "?123", "АБВ", "=\\<", "Пробел", "Недавние", "Категория",
                TABLET_TAB, TABLET_CAPS_LOCK, TABLET_CURSOR_LEFT, TABLET_CURSOR_RIGHT)
        val pill = !numeric && (key.value in listOf("АБВ", "↵") || key.value == "?123" && bottom)
        val actionKey = key.value == "↵"
        val activeCaps = key.value == TABLET_CAPS_LOCK && capsLocked
        val actionAccent = (actionKey || activeCaps) && down !== key
        val space = key.value == "Пробел"
        val symbolSpace = space && (pad || numberField)
        val r = RectF(key.rect).apply { inset(KeyboardGeometry.horizontalInset(d, resources, page == KeyboardPage.LETTERS && key.value.singleOrNull()?.isDigit() == true && key.rect.height() < rowHeight), keyFaceInset(key)) }
        if (symbols && !bottom && numberRow) r.bottom = r.top + rowHeight
        if (pad && !bottom) r.bottom = key.rect.bottom - 1.5f * d
        if (key.operator && rail != null) {
            canvas.save()
            canvas.clipRect(rail)
        }
        if (!key.operator && (borders || down === key || pill || space || actionKey || activeCaps || (pad && special))) {
            val fullRadius = minOf(r.width(), r.height()).coerceAtLeast(0f) / 2f
            val capsule = (pill && (actionKey || !tabletRows)) || (!borders && space && !numeric)
            val radius = if (capsule) fullRadius else minOf(cornerRadius, fullRadius)
            if (keyDepth && (down !== key || swiping)) {
                val offset = minOf(1.5f * d, key.rect.bottom - r.bottom)
                if (offset > 0f) {
                    paint.color = KEY_SHADOW_COLOR
                    canvas.drawRoundRect(r.left, r.top + offset, r.right, r.bottom + offset, radius, radius, paint)
                }
            }
            paint.color = when {
                down === key && !swiping -> p.pressed
                actionAccent -> p.accent
                special && (!space || symbolSpace) -> p.special
                else -> p.key
            }
            canvas.drawRoundRect(r, radius, radius, paint)
        }
        if (cursorFeedback) {
            if (key.operator && rail != null) canvas.restore()
            continue
        }
        val label = when {
            symbolSpace -> "␣"
            numberField && key.value == "-" -> "−"
            space -> if (!showLanguageOnSpace) "" else if (russian) "Русский" else "English"
            key.value == TABLET_TAB -> "⇥"
            key.value == TABLET_CURSOR_LEFT -> "←"
            key.value == TABLET_CURSOR_RIGHT -> "→"
            key.value == "АБВ" && !russian -> "ABC"
            upper && !symbols && !pad && key.value.length == 1 -> key.value.uppercase()
            else -> key.value
        }
        val emojiComma = (bottom || tabletLetters) && page == KeyboardPage.LETTERS && key.value == "," && !emojiKey && !emojiSearching
        val icon = when {
            key.value != "↵" -> KeyboardIcons.resource(key.value, upper, capsLocked && !tabletLetters)
            emojiSearching -> R.drawable.ic_search
            else -> enterIcon
        }
        if (icon != null) icons.draw(canvas, icon, r, if (actionAccent) p.onAccent else p.text, KeyboardIcons.KEY_SIZE * d)
        else if (label.isNotEmpty()) {
            paint.color = when {
                key === preview -> Appearance.mix(p.text, p.pressed, .65f)
                space && !symbolSpace -> p.muted
                else -> keyInk
            }
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = keyTypeface
            val x = r.centerX()
            val y = if (key.operator) key.labelY else r.centerY()
            if (key.value == "Цифры") {
                paint.typeface = keyTypeface
                paint.textSize = 12 * hintUnit
                canvas.drawText("1 2", x, y - .9f * d, paint)
                canvas.drawText("3 4", x, y + 12 * d, paint)
            } else {
                paint.textSize = when {
                    space && !symbolSpace -> 12.5f
                    key.operator || pad && key.value == "%" -> 18f
                    pad && label.singleOrNull()?.isDigit() == true -> 28f
                    label.length > 2 -> 17f
                    else -> 26f
                } * fontUnit
                if (!pad && !symbols && label.singleOrNull()?.isLetterOrDigit() == true) paint.textSize = letterSize
                paint.textSize = if (label.length == 1 && label[0] in '0'..'9') digitSize else KeyboardTypography.fit(paint, listOf(label), paint.textSize, r.width() - 4 * d, r.height() - 4 * d)
                val baseline = when {
                    (bottomUtility || tabletLetters) && (label == "." || label == ",") ->
                        r.top + r.height() * (2f / 3f) + KeyboardTypography.inkCenterOffset(paint, ".")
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
        val hint = when {
            symbols && showSymbolHints && !KeyboardTextContext.isSingleDigit(key.value) ->
                KeyboardSymbolAlternates.find(page, russian, key.value)?.default
            page == KeyboardPage.LETTERS && (holdDigits || showSymbolHints) ->
                KeyboardLetterAlternates.hint(key.value, russian, holdDigits, showSymbolHints)
            else -> null
        }
        if (hint != null) {
            val hintLabel = if (upper && !symbols) hint.uppercase() else hint
            paint.textSize = minOf(10.7f * hintUnit, letterSize * .46f, r.height() * .25f)
            paint.color = Appearance.mix(p.text, p.muted, .65f)
            paint.textAlign = Paint.Align.LEFT
            paint.getTextBounds(hintLabel, 0, hintLabel.length, hintInk)
            val inset = minOf(3.5f * d, r.width() * .12f)
            canvas.drawText(hintLabel, r.right - inset - hintInk.right,
                r.top + minOf(3.6f * d, r.height() * .09f) - paint.ascent() * .78f, paint)
        }
    }
    if (overlayHost == null) {
        if (drawTrail(canvas)) postInvalidateOnAnimation()
        drawKeyPreview(canvas, 0f)
    }
}

internal fun KeyboardSurface.keyFontSize(
    size: Float, scale: Float = keyLabelScale, maximumManualScale: Float = Float.POSITIVE_INFINITY,
) = fontSize.pixels(
    size, d, Appearance.prefs(context).getInt(KeyboardPreferences.FONT, 0), maximumManualScale,
) * scale

private fun KeyboardSurface.previewedLetter(): KeyArea? =
    down?.takeIf { wordSwipeLayout && !privateField && !swiping && !held && isLetter(it) }

internal data class ReleasedLetterPreview(val key: KeyArea, val label: String, val until: Long)

private const val PREVIEW_AFTER_RELEASE_MS = 75L

internal fun KeyboardSurface.keepShortTapPreview() {
    val key = previewedLetter() ?: return
    if (!KeyboardPreferences.keyPressPreviewEnabled(Appearance.prefs(context))) return
    val until = SystemClock.uptimeMillis() + PREVIEW_AFTER_RELEASE_MS
    releasedPreview = ReleasedLetterPreview(key, if (upper) key.value.uppercase() else key.value, until)
    (overlayHost ?: this).postInvalidateDelayed(PREVIEW_AFTER_RELEASE_MS)
}

internal fun KeyboardSurface.drawKeyPreview(canvas: Canvas, topLimit: Float) {
    val released = releasedPreview?.takeIf { down == null && SystemClock.uptimeMillis() < it.until }
    val key = released?.key ?: previewedLetter() ?: return
    if (!KeyboardPreferences.keyPressPreviewEnabled(Appearance.prefs(context))) return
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
