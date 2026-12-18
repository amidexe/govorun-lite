// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.Paint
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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import com.product.ui.ProductTokens
import kotlin.math.PI
import kotlin.math.sin
import ru.govorun.keyboard.EmbeddedVoiceProvider
import ru.govorun.keyboard.R

internal class GestureStage(lesson: GestureExample, private val phase: Float, val still: Boolean) {
    val movement = FastOutSlowInEasing.transform(when (lesson) {
        GestureExample.LANGUAGE -> fraction(.17f, .37f)
        GestureExample.CURSOR -> fraction(.32f, .56f)
        GestureExample.SELECT -> fraction(.34f, .76f)
        else -> fraction(.22f, .72f)
    })
    val released = phase >= if (lesson == GestureExample.LANGUAGE) .40f else .78f
    val fold = when (lesson) {
        GestureExample.FOLD -> if (still) 0f else fraction(.78f, .94f)
        GestureExample.EXPAND -> if (still) 1f else 1f - fraction(.78f, .94f)
        else -> 0f
    }
    val contact = when {
        still -> 1f
        lesson == GestureExample.LANGUAGE -> fraction(.07f, .17f) * (1f - fraction(.37f, .43f))
        else -> fraction(.07f, .2f) * (1f - fraction(.72f, .84f))
    }
    val edgeRepeat = (10f * fraction(.56f, .76f)).toInt() / 10f
    val secondContact = if (still) 1f else fraction(.23f, .32f) * (1f - fraction(.77f, .86f))
    val compactCancelVisible = still || (phase >= .18f && phase <= .87f)
    val speechLevel get() = if (still) .42f else .43f + .27f * sin(phase * 8f * PI).toFloat()

    private fun fraction(start: Float, end: Float) = ((phase - start) / (end - start)).coerceIn(0f, 1f)
}

// Fixed Russian diagram; the interactive lesson uses the IME's own surface and decoder.
private const val WIDTH = 304f
private const val HEIGHT = 164f
private const val COMPACT_HEIGHT = 84f
private const val BAR_Y = 24f
private const val BAR_TRAVEL = 110f
private const val MARGIN = 12f
private const val SELECTION_DRAG = 72f
private const val SELECTION_RETREAT = 24f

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
        GestureExample.CURSOR -> listOf(key(' '), Offset(MARGIN + 5f, key(' ').y))
        GestureExample.SELECT -> {
            val start = key(' ')
            val end = start + Offset(SELECTION_DRAG, 0f)
            listOf(start, end, end - Offset(SELECTION_RETREAT, 0f))
        }
        GestureExample.LANGUAGE -> listOf(key(' '), key(' ') + Offset(54f, 0f))
        GestureExample.DELETE -> listOf(key('⌫'), key('⌫') - Offset(91f, 0f))
        GestureExample.FOLD -> listOf(Offset(birdX, BAR_Y), Offset(birdX, BAR_Y + 62f))
        GestureExample.EXPAND -> listOf(Offset(WIDTH / 2, BAR_Y + BAR_TRAVEL), Offset(WIDTH / 2, BAR_Y + BAR_TRAVEL - 57f))
        GestureExample.DISCARD -> listOf(middle, middle - Offset(side, 0f))
        GestureExample.DICTATION -> listOf(Offset(birdX, BAR_Y), Offset(WIDTH / 2, BAR_Y))
    }
}

private fun DrawScope.icon(painter: Painter, center: Offset, tint: Color, size: Float = 17f) {
    // Render the vectors at screen resolution inside the scaled diagram.
    val pixelScale = (this.size.width / WIDTH).coerceAtLeast(1f)
    val pixelSize = size * pixelScale
    withTransform({
        translate(center.x - size / 2, center.y - size / 2)
        scale(1f / pixelScale, 1f / pixelScale, pivot = Offset.Zero)
    }) {
        with(painter) { draw(Size(pixelSize, pixelSize), colorFilter = ColorFilter.tint(tint)) }
    }
}

private fun DrawScope.rounded(rect: Rect, color: Color, radius: Float = 4f) {
    drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(radius))
}

@Composable
internal fun RecordingHeaderExample() {
    val colors = MaterialTheme.colorScheme
    val provider = LocalContext.current.applicationContext as EmbeddedVoiceProvider
    val bird = painterResource(R.drawable.ic_govorun_bird)
    val cancel = painterResource(R.drawable.ic_dictation_cancel)
    val paint = remember(colors.onSurfaceVariant) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.onSurfaceVariant.toArgb() }
    }
    val birdX = if (provider.keyboardControlsOnLeft) 33f else WIDTH - 33f
    Canvas(Modifier.fillMaxWidth().aspectRatio(WIDTH / 48f)
        .background(colors.surfaceContainerLow, RoundedCornerShape(ProductTokens.Radius.Md))) {
        withTransform({ scale(size.width / WIDTH, size.height / 48f, pivot = Offset.Zero) }) {
            rounded(Rect(MARGIN, 8f, WIDTH - MARGIN, 40f), colors.onSurface.copy(alpha = .105f), 7f)
            icon(cancel, Offset(WIDTH - birdX, BAR_Y), colors.onSurfaceVariant, 20f)
            icon(bird, Offset(birdX, BAR_Y), colors.onSurfaceVariant, 20f)
            drawIntoCanvas {
                drawRecordingEqualizer(it.nativeCanvas, WIDTH / 2f, BAR_Y, 18f, .42f, paint)
            }
        }
    }
}

@Composable
internal fun GestureIllustration(lesson: GestureExample, stage: () -> GestureStage, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val provider = LocalContext.current.applicationContext as EmbeddedVoiceProvider
    val birdX = if (provider.keyboardControlsOnLeft) 33f else WIDTH - 33f
    val bird = painterResource(R.drawable.ic_govorun_bird)
    val backspace = painterResource(R.drawable.ic_backspace)
    val cancel = painterResource(R.drawable.ic_dictation_cancel)
    val enter = painterResource(R.drawable.ic_enter)
    val expand = painterResource(R.drawable.ic_keyboard)
    val restore = painterResource(R.drawable.ic_restore_dictation)
    val edit = painterResource(com.product.ui.R.drawable.ic_keyboard_text_official)
    val route = remember(lesson, birdX) { routeFor(lesson, birdX) }
    val holdRoute = remember(route) { listOf(route.first()) }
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
    val recordingPaint = remember(colors.onSurfaceVariant) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.onSurfaceVariant.toArgb() }
    }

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
                icon(if (frame.compactCancelVisible) cancel else edit, slot(1),
                    if (frame.compactCancelVisible) accent else colors.onSurfaceVariant)
                icon(backspace, slot(3), colors.onSurfaceVariant)
                icon(enter, slot(4), colors.onSurfaceVariant)
                val traveling = !frame.still && frame.compactCancelVisible
                val position = if (traveling) middle + (route.last() - middle) * frame.movement else middle
                if (!traveling || !frame.released) {
                    // The moving bird itself shows the drag. Fade it as it reaches the cancel icon.
                    val opacity = if (traveling) ((1f - frame.movement) / .32f).coerceIn(0f, 1f) else 1f
                    icon(bird, position, accent.copy(alpha = opacity), 20f)
                    if (frame.compactCancelVisible && opacity > .5f) {
                        drawIntoCanvas {
                            drawCompactRecordingEqualizer(it.nativeCanvas, position.x, position.y, .75f,
                                frame.speechLevel, recordingPaint)
                        }
                    }
                }
            } else {
                clipRect(MARGIN, 10f, WIDTH - MARGIN, HEIGHT - 11f) {
                    translate(top = frame.fold * BAR_TRAVEL) {
                        for ((key, rect) in keyBounds) {
                            val active = key in glyphs || ((lesson.trackpad || languageLabels.isNotEmpty()) && key == ' ') ||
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
                                } else if (frame.movement == 0f) {
                                    val p = rect.center + Offset(0f, 3f)
                                    drawLine(accent, p - Offset(10f, 0f), p + Offset(10f, 0f), 1.4f)
                                    for (end in listOf(-10f, 10f)) drawLine(accent, p + Offset(end, 0f), p + Offset(end, -3f), 1.4f)
                                }
                            }
                        }
                        when (lesson) {
                            GestureExample.CURSOR, GestureExample.SELECT, GestureExample.DELETE -> {
                                // The result is an abstract line of words, without an editable sample field.
                                val selectionStart = 86f
                                val selectionTravel = (SELECTION_DRAG + SELECTION_RETREAT) * frame.movement
                                val selectionEnd = selectionStart + minOf(selectionTravel, 2 * SELECTION_DRAG - selectionTravel)
                                if (lesson == GestureExample.SELECT && selectionEnd > selectionStart) {
                                    rounded(Rect(selectionStart, BAR_Y - 9, selectionEnd, BAR_Y + 9), keyAccent, 3f)
                                }
                                val centers = listOf(105f, 144f, 186f)
                                centers.forEachIndexed { i, x ->
                                    val half = if (i == 1) 13f else 18f
                                    val selected = lesson == GestureExample.DELETE && i > 0 && frame.movement > (2 - i) * .5f
                                    if (!selected || !frame.released || frame.still)
                                        rounded(Rect(x - half, BAR_Y - 2, x + half, BAR_Y + 2),
                                            if (selected) accent else colors.onSurfaceVariant.copy(alpha = .38f), 2f)
                                }
                                if (lesson.trackpad) {
                                    val x = if (lesson == GestureExample.CURSOR)
                                        208f - 53f * frame.movement - 44f * frame.edgeRepeat else selectionEnd
                                    drawLine(accent, Offset(x, BAR_Y - 7), Offset(x, BAR_Y + 7), 2f, StrokeCap.Round)
                                }
                            }
                            GestureExample.WORD -> Unit
                            else -> {
                                val folding = lesson == GestureExample.FOLD || lesson == GestureExample.EXPAND
                                val recordingFold = lesson == GestureExample.FOLD
                                val halfHeight = 12f + 7f * frame.fold
                                rounded(Rect(MARGIN, BAR_Y - halfHeight, WIDTH - MARGIN, BAR_Y + halfHeight),
                                    if (folding) keyAccent else neutral, 7f + 12f * frame.fold)
                                val x = birdX + (WIDTH / 2 - birdX) * frame.fold
                                icon(bird, Offset(x, BAR_Y), if (folding) colors.onSurfaceVariant else accent)
                                val step = (WIDTH - 2 * MARGIN) / 5f
                                if (recordingFold) {
                                    val cancelStart = WIDTH - birdX
                                    val cancelX = cancelStart + (MARGIN + 1.5f * step - cancelStart) * frame.fold
                                    icon(cancel, Offset(cancelX, BAR_Y), colors.onSurfaceVariant)
                                    drawIntoCanvas {
                                        if (frame.fold < .5f) {
                                            drawRecordingEqualizer(it.nativeCanvas, WIDTH / 2f, BAR_Y, 18f,
                                                frame.speechLevel, recordingPaint)
                                        } else {
                                            drawCompactRecordingEqualizer(it.nativeCanvas, x, BAR_Y, .75f,
                                                frame.speechLevel, recordingPaint)
                                        }
                                    }
                                }
                                if (folding && frame.fold > 0f) {
                                    val tint = colors.onSurfaceVariant.copy(alpha = frame.fold * .68f)
                                    val controls = listOf(0 to expand, 3 to backspace, 4 to enter)
                                    if (!recordingFold) icon(edit, Offset(MARGIN + 1.5f * step, BAR_Y), tint)
                                    controls.forEach { (slot, glyph) ->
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
            if (lesson.compactRecording) {
                if (!frame.compactCancelVisible && !frame.released) drawGesture(holdRoute, frame, accent)
            } else if (!changingPanel || !frame.released || frame.still) {
                drawGesture(route, frame, accent)
            }
            if (lesson == GestureExample.SELECT && frame.secondContact > 0f) {
                val second = keyBounds.getValue('с').center
                drawCircle(accent.copy(alpha = .16f * frame.secondContact), 10f, second)
                drawCircle(accent.copy(alpha = .88f * frame.secondContact), 10f, second, style = Stroke(1.5f))
                drawCircle(accent.copy(alpha = frame.secondContact), 2.5f, second)
            }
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
