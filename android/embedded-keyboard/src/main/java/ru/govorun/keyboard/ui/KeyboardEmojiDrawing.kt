// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R
import ru.govorun.keyboard.KeyboardTypography
import android.text.TextPaint
import android.text.TextUtils
import android.view.animation.DecelerateInterpolator
import kotlin.math.hypot

internal data class EmojiCell(val key: KeyArea, val face: RectF, val section: String?, val slot: String)

internal fun List<EmojiCell>.emojiDropTarget(section: String, x: Float, y: Float, accepts: (String) -> Boolean): String? {
    val cells = asSequence().filter { it.section == section }
    val hit = cells.firstOrNull { it.key.rect.contains(x, y) }
    if (hit != null) return hit.slot.takeIf(accepts)
    val rowEnd = cells.lastOrNull { y >= it.key.rect.top && y < it.key.rect.bottom }
    if (rowEnd != null && x >= rowEnd.key.rect.right) return rowEnd.slot.takeIf(accepts)
    return cells.minByOrNull { hypot(x - it.key.rect.centerX(), y - it.key.rect.centerY()) }
        ?.takeIf { withinEmojiDropMargin(it.key.rect, x, y) }?.slot?.takeIf(accepts)
}

private fun withinEmojiDropMargin(rect: RectF, x: Float, y: Float): Boolean =
    x in (rect.left - rect.width() * .5f)..(rect.right + rect.width() * .5f) &&
        y in (rect.top - rect.height() * .25f)..(rect.bottom + rect.height() * .25f)

internal fun List<String>.pinsFirst(pins: Set<String>): List<String> {
    if (pins.isEmpty()) return this
    val (pinned, remaining) = partition { it in pins }
    return pinned + remaining
}

internal fun Paint.drawEmojiCap(canvas: Canvas, face: RectF, unit: Float, color: Int) {
    this.color = color
    val body = RectF(face).apply { inset(2 * unit, 3 * unit) }
    canvas.drawRoundRect(body, 6 * unit, 6 * unit, this)
}

internal class EmojiCategoryMarker(invalidateFrame: () -> Unit) {
    private var target = -1
    private var position = 0f
    private var pitch = 0f
    private val move = ValueAnimator().apply {
        duration = 140
        interpolator = DecelerateInterpolator()
        addUpdateListener {
            position = it.animatedValue as Float
            invalidateFrame()
        }
    }

    fun select(index: Int, tabWidth: Float) {
        pitch = tabWidth
        if (index == target) return
        val wasVisible = target >= 0
        target = index
        move.cancel()
        if (index < 0) return
        if (wasVisible && ValueAnimator.areAnimatorsEnabled()) {
            move.setFloatValues(position, index.toFloat())
            move.start()
        } else position = index.toFloat()
    }

    fun draw(canvas: Canvas, paint: Paint, strip: RectF, offset: Float, unit: Float, color: Int) {
        if (target < 0) return
        paint.color = color
        val x = strip.left + (position + .5f) * pitch - offset
        canvas.drawRoundRect(x - 9 * unit, strip.bottom - 3 * unit, x + 9 * unit,
            strip.bottom - 2 * unit, unit / 2, unit / 2, paint)
    }
}

internal fun TextPaint.drawEmojiSearchField(
    canvas: Canvas, face: RectF, unit: Float, palette: Palette, icons: KeyboardIcons,
    query: String, pressed: Boolean,
) {
    val field = RectF(face).apply { inset(0f, maxOf(4 * unit, (height() - 32 * unit) / 2)) }
    color = if (pressed) palette.pressed else palette.special
    canvas.drawRoundRect(field, field.height() / 2, field.height() / 2, this)
    val icon = RectF(face.left + 7 * unit, face.top, face.left + 31 * unit, face.bottom)
    icons.draw(canvas, R.drawable.ic_search, icon, palette.muted, 17 * unit)
    val start = icon.right + 4 * unit
    val shown = TextUtils.ellipsize(query.ifEmpty { "Поиск" }, this,
        (face.right - start - 8 * unit).coerceAtLeast(0f), TextUtils.TruncateAt.START).toString()
    drawEmojiLabel(canvas, shown, start, face.centerY(), if (query.isEmpty()) palette.muted else palette.text, Paint.Align.LEFT)
    val cursor = if (query.isEmpty()) start else start + measureText(shown) + unit
    color = palette.text
    canvas.drawRect(cursor, face.centerY() - 8 * unit, cursor + unit, face.centerY() + 8 * unit, this)
}

private const val PIN_HINT_FIRST_LINE = "Удерживайте смайлик,"
private const val PIN_HINT_SECOND_LINE = "чтобы закрепить"
internal const val EMOJI_PIN_HINT = "$PIN_HINT_FIRST_LINE $PIN_HINT_SECOND_LINE"

internal fun Paint.drawEmojiPinHint(canvas: Canvas, bounds: RectF, unit: Float, color: Int) {
    if (bounds.isEmpty) return
    textSize = 11 * unit
    val x = bounds.centerX()
    val y = bounds.centerY()
    if (measureText(EMOJI_PIN_HINT) <= bounds.width()) {
        drawEmojiLabel(canvas, EMOJI_PIN_HINT, x, y, color, Paint.Align.CENTER)
    } else if (maxOf(measureText(PIN_HINT_FIRST_LINE), measureText(PIN_HINT_SECOND_LINE)) <= bounds.width()) {
        drawEmojiLabel(canvas, PIN_HINT_FIRST_LINE, x, y - 6.5f * unit, color, Paint.Align.CENTER)
        drawEmojiLabel(canvas, PIN_HINT_SECOND_LINE, x, y + 6.5f * unit, color, Paint.Align.CENTER)
    }
}

internal fun Paint.drawEmojiLabel(canvas: Canvas, value: String, x: Float, y: Float, color: Int, align: Paint.Align) {
    this.color = color
    textAlign = align
    canvas.drawText(value, x, y + KeyboardTypography.inkCenterOffset(this, value), this)
}

internal fun Paint.fadeEmojiGrid(
    canvas: Canvas, grid: RectF, unit: Float, color: Int, horizontal: Boolean, cutout: PorterDuffXfermode?,
) {
    val size = 10 * unit
    val fade = if (horizontal) RectF(grid.right - size, grid.top, grid.right, grid.bottom)
        else RectF(grid.left, grid.bottom - size, grid.right, grid.bottom)
    val from = color and 0x00ffffff
    shader = if (horizontal) LinearGradient(fade.left, 0f, fade.right, 0f, from, color, Shader.TileMode.CLAMP)
        else LinearGradient(0f, fade.top, 0f, fade.bottom, from, color, Shader.TileMode.CLAMP)
    xfermode = cutout
    canvas.drawRect(fade, this)
    xfermode = null
    shader = null
}
