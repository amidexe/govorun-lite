// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import com.product.ui.ProductTokens
import ru.govorun.keyboard.EmbeddedVoiceProvider
import ru.govorun.keyboard.R

internal class GestureStage(lesson: GestureExample, private val phase: Float, val still: Boolean) {
    val movement = FastOutSlowInEasing.transform(when (lesson) {
        GestureExample.LANGUAGE -> fraction(.17f, .37f)
        GestureExample.CURSOR -> fraction(.35f, .72f)
        else -> fraction(.22f, .72f)
    })
    val released = phase >= if (lesson == GestureExample.LANGUAGE) .40f else .78f
    val fold = when (lesson) {
        GestureExample.FOLD -> if (still) 0f else fraction(.68f, .91f)
        GestureExample.EXPAND -> if (still) 1f else 1f - fraction(.68f, .91f)
        else -> 0f
    }
    val contact = when {
        still -> 1f
        lesson == GestureExample.LANGUAGE -> fraction(.07f, .17f) * (1f - fraction(.37f, .43f))
        else -> fraction(.07f, .2f) * (1f - fraction(.72f, .84f))
    }
    private fun fraction(start: Float, end: Float) = ((phase - start) / (end - start)).coerceIn(0f, 1f)
}

// Fixed Russian diagram; the interactive lesson uses the IME's own surface and decoder.
private const val WIDTH = 304f
private const val HEIGHT = 164f
private const val COMPACT_HEIGHT = 84f
private const val BAR_Y = 24f
private const val BAR_TRAVEL = 116f
private const val MARGIN = 12f

private val keyBounds: Map<Char, Rect> = buildMap {
    fun row(keys: String, y: Float, widths: List<Float> = List(keys.length) { 1f }) {
        val unit = (WIDTH - 2 * MARGIN) / widths.sum()
        var x = MARGIN
        keys.forEachIndexed { i, key ->
            val end = x + unit * widths[i]
            put(key, Rect(x + 1.5f, y, end - 1.5f, y + 22f))
            x = end
        }
    }
    row("йцукенгшщзх", 43f)
    row("фывапролджэ", 71f)
    row("⇧ячсмитьбю⌫", 99f, listOf(1.3f) + List(9) { 1f } + 1.3f)
    row("#,◎ .↵", 127f, listOf(1.5f, 1f, 1f, 4f, 1f, 1.5f))
}

private fun routeFor(lesson: GestureExample, birdX: Float): List<Offset> {
    fun key(c: Char) = keyBounds.getValue(c).center
    val middle = Offset(WIDTH / 2, COMPACT_HEIGHT / 2)
    val side = (WIDTH - 2 * MARGIN) / 5f
    return when (lesson) {
        GestureExample.WORD -> EXAMPLE_WORD.map(::key)
        GestureExample.CURSOR -> listOf(key(' '), key(' ') - Offset(49f, 0f))
        GestureExample.LANGUAGE -> listOf(key(' '), key(' ') + Offset(54f, 0f))
        GestureExample.DELETE -> listOf(key('⌫'), key('⌫') - Offset(91f, 0f))
        GestureExample.FOLD -> listOf(Offset(WIDTH / 2, BAR_Y), Offset(WIDTH / 2, BAR_Y + 57f))
        GestureExample.EXPAND -> listOf(Offset(WIDTH / 2, BAR_Y + BAR_TRAVEL), Offset(WIDTH / 2, BAR_Y + BAR_TRAVEL - 57f))
        GestureExample.DISCARD -> listOf(middle, middle - Offset(side, 0f))
        GestureExample.DICTATION -> listOf(Offset(birdX, BAR_Y), Offset(WIDTH / 2, BAR_Y))
    }
}

private fun DrawScope.icon(painter: Painter, center: Offset, tint: Color, size: Float = 17f) {
    translate(center.x - size / 2, center.y - size / 2) {
        with(painter) { draw(Size(size, size), colorFilter = ColorFilter.tint(tint)) }
    }
}

private fun DrawScope.rounded(rect: Rect, color: Color, radius: Float = 4f) {
    drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(radius))
}

@Composable
internal fun GestureIllustration(lesson: GestureExample, stage: () -> GestureStage, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val provider = LocalContext.current.applicationContext as EmbeddedVoiceProvider
    val birdX = if (provider.keyboardControlsOnLeft) 33f else WIDTH - 33f
    val bird = painterResource(R.drawable.ic_govorun_bird)
    val backspace = painterResource(R.drawable.ic_backspace)
    val trash = painterResource(R.drawable.ic_record_trash)
    val enter = painterResource(R.drawable.ic_enter)
    val expand = painterResource(R.drawable.ic_keyboard)
    val restore = painterResource(R.drawable.ic_restore_dictation)
    val edit = painterResource(com.product.ui.R.drawable.ic_keyboard_text_official)
    val route = remember(lesson, birdX) { routeFor(lesson, birdX) }
    val measurer = rememberTextMeasurer()
    val glyphStyle = MaterialTheme.typography.labelLarge.copy(fontSize = with(LocalDensity.current) { 15f.toSp() })
    val glyphs = remember(measurer, glyphStyle, lesson) {
        if (lesson == GestureExample.WORD) EXAMPLE_WORD.associateWith { measurer.measure(it.toString(), style = glyphStyle) }
        else emptyMap()
    }
    val languageLabels = remember(measurer, glyphStyle, lesson) {
        if (lesson == GestureExample.LANGUAGE) listOf("Русский", "English").map { measurer.measure(it, style = glyphStyle) }
        else emptyList()
    }
    // A word swipe only needs the four rows of keys.
    val topInset = if (lesson == GestureExample.WORD) 30f else 0f
    val height = (if (lesson.compactRecording) COMPACT_HEIGHT else HEIGHT) - topInset
    val background = colors.surfaceContainerLow
    val neutral = colors.onSurface.copy(alpha = .105f)
    val accent = colors.primary
    val keyAccent = accent.copy(alpha = .28f)

    // No touch or editor semantics here. Horizontal swipes on the illustration belong to the pager.
    Canvas(modifier.fillMaxWidth().aspectRatio(WIDTH / height)
        .background(background, RoundedCornerShape(ProductTokens.Radius.Md))) {
        val frame = stage()
        val sx = size.width / WIDTH
        val sy = size.height / height
        withTransform({
            scale(sx, sy, pivot = Offset.Zero)
            translate(top = -topInset)
        }) {
            if (lesson.compactRecording) {
                val middle = Offset(WIDTH / 2, height / 2)
                val step = (WIDTH - 2 * MARGIN) / 5f
                fun slot(i: Int) = Offset(MARGIN + (i + .5f) * step, middle.y)
                rounded(Rect(MARGIN, middle.y - 19, WIDTH - MARGIN, middle.y + 19), neutral, 12f)
                icon(expand, slot(0), colors.onSurfaceVariant)
                icon(trash, slot(1), accent)
                icon(backspace, slot(3), colors.onSurfaceVariant)
                icon(enter, slot(4), colors.onSurfaceVariant)
                val traveling = !frame.still && !frame.released
                val position = if (traveling) middle + (route.last() - middle) * frame.movement else middle
                icon(bird, position, accent, 20f)
            } else {
                clipRect(MARGIN, 10f, WIDTH - MARGIN, HEIGHT - 11f) {
                    translate(top = frame.fold * BAR_TRAVEL) {
                        for ((key, rect) in keyBounds) {
                            val active = key in glyphs || ((lesson == GestureExample.CURSOR || languageLabels.isNotEmpty()) && key == ' ') ||
                                (lesson == GestureExample.DELETE && key == '⌫')
                            rounded(rect, if (active) keyAccent else neutral)
                            glyphs[key]?.let { layout ->
                                drawText(layout, color = colors.onSurface, topLeft = rect.center -
                                    Offset(layout.size.width / 2f, layout.size.height / 2f))
                            }
                            if (active && key == '⌫') icon(backspace, rect.center, accent, 15f)
                            if (active && key == ' ') {
                                if (languageLabels.isNotEmpty()) {
                                    val label = languageLabels[if (frame.released) 1 else 0]
                                    drawText(label, color = colors.onSurface, topLeft = rect.center -
                                        Offset(label.size.width / 2f, label.size.height / 2f))
                                } else {
                                    val p = rect.center + Offset(0f, 3f)
                                    drawLine(accent, p - Offset(10f, 0f), p + Offset(10f, 0f), 1.4f)
                                    for (end in listOf(-10f, 10f)) drawLine(accent, p + Offset(end, 0f), p + Offset(end, -3f), 1.4f)
                                }
                            }
                        }
                        when (lesson) {
                            GestureExample.CURSOR, GestureExample.DELETE -> {
                                // The result is an abstract line of words, without an editable sample field.
                                val centers = listOf(105f, 144f, 186f)
                                centers.forEachIndexed { i, x ->
                                    val half = if (i == 1) 13f else 18f
                                    val selected = lesson == GestureExample.DELETE && i > 0 && frame.movement > (2 - i) * .5f
                                    if (!selected || !frame.released || frame.still)
                                        rounded(Rect(x - half, BAR_Y - 2, x + half, BAR_Y + 2),
                                            if (selected) accent else colors.onSurfaceVariant.copy(alpha = .38f), 2f)
                                }
                                if (lesson == GestureExample.CURSOR) {
                                    val x = 208f - 48f * frame.movement
                                    drawLine(accent, Offset(x, BAR_Y - 7), Offset(x, BAR_Y + 7), 2f, StrokeCap.Round)
                                }
                            }
                            GestureExample.WORD -> Unit
                            else -> {
                                val folding = lesson == GestureExample.FOLD || lesson == GestureExample.EXPAND
                                rounded(Rect(MARGIN, BAR_Y - 12, WIDTH - MARGIN, BAR_Y + 12),
                                    if (folding) keyAccent else neutral, 7f)
                                val x = birdX + (WIDTH / 2 - birdX) * frame.fold
                                icon(bird, Offset(x, BAR_Y), if (folding) colors.onSurfaceVariant else accent)
                                if (folding && frame.fold > 0f) {
                                    val step = (WIDTH - 2 * MARGIN) / 5f
                                    val tint = colors.onSurfaceVariant.copy(alpha = frame.fold * .68f)
                                    listOf(0 to expand, 1 to edit, 3 to backspace, 4 to enter).forEach { (slot, glyph) ->
                                        icon(glyph, Offset(MARGIN + (slot + .5f) * step, BAR_Y), tint)
                                    }
                                }
                                if (lesson == GestureExample.DICTATION && frame.released && !frame.still) {
                                    val actionX = if (birdX > WIDTH / 2) 79f else WIDTH - 79f
                                    icon(restore, Offset(actionX, BAR_Y), accent)
                                }
                            }
                        }
                    }
                }
            }
            val changingPanel = lesson == GestureExample.FOLD || lesson == GestureExample.EXPAND
            if (!changingPanel || !frame.released || frame.still) drawGesture(route, frame, accent)
        }
    }
}

private fun DrawScope.drawGesture(route: List<Offset>, frame: GestureStage, color: Color) {
    val first = route.first()
    if (route.size == 1) {
        drawCircle(color.copy(alpha = .32f), 10f + 4f * frame.contact, first, style = Stroke(1.8f))
        return
    }
    // A faint route also makes the direction clear during the hold at the start of the loop.
    for (i in 1 until route.size) {
        drawLine(color.copy(alpha = .26f), route[i - 1], route[i], 1.4f, StrokeCap.Round)
    }
    val end = route.last()
    val direction = (end - route[route.lastIndex - 1]).let { it / it.getDistance() }
    val normal = Offset(-direction.y, direction.x)
    for (side in listOf(-1f, 1f)) {
        drawLine(color.copy(alpha = .75f), end - direction * 5f + normal * side * 3f,
            end, 1.4f, StrokeCap.Round)
    }
    // Leave the trace visible briefly after release so the end of the gesture can be read.
    val strength = if (frame.released) .65f else 1f
    var remaining = (1 until route.size).sumOf { (route[it] - route[it - 1]).getDistance().toDouble() }.toFloat() * frame.movement
    var tip = first
    for (i in 1 until route.size) {
        val segment = route[i] - route[i - 1]
        val length = segment.getDistance()
        tip = route[i - 1] + segment * (remaining / length).coerceIn(0f, 1f)
        drawLine(color.copy(alpha = .72f * strength), route[i - 1], tip, 2.6f, StrokeCap.Round)
        remaining -= length
        if (remaining <= 0f) break
    }
    val radius = 8f + 3.5f * frame.contact
    drawCircle(color.copy(alpha = .16f * strength), radius, tip)
    drawCircle(color.copy(alpha = .88f * strength), radius, tip, style = Stroke(1.5f))
    drawCircle(color, 2.5f, first)
}
