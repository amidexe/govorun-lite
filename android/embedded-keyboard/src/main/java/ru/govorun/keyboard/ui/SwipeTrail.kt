// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.*
import android.os.Build
import android.os.SystemClock
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.pow

internal enum class TrailStyle(val label: String) {
    CLASSIC("Классический"), SOFT("Мягкий"), OFF("Выключен");

    companion object {
        const val PREF = "swipe_trail"
        fun from(value: String?) = entries.firstOrNull { it.name == value } ?: SOFT
    }
}

/** Visual feedback only. The recognizer receives the original touch samples. */
internal class SwipeTrail {
    private data class Dot(val x: Float, val y: Float, val time: Long)
    private val dots = ArrayDeque<Dot>(256)
    private val path = Path()
    private val measure = PathMeasure()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val position = FloatArray(2)
    private val tangent = FloatArray(2)
    private val vertices = FloatArray(SAMPLES * 8)
    private val colors = IntArray(SAMPLES * 4)
    private val indices = ShortArray((SAMPLES - 1) * 18).also { mesh ->
        var i = 0
        for (sample in 0 until SAMPLES - 1) for (band in 0 until 3) {
            val a = sample * 4 + band
            mesh[i++] = a.toShort()
            mesh[i++] = (a + 4).toShort()
            mesh[i++] = (a + 1).toShort()
            mesh[i++] = (a + 1).toShort()
            mesh[i++] = (a + 4).toShort()
            mesh[i++] = (a + 5).toShort()
        }
    }
    private var released: Long? = null
    val hasStroke: Boolean get() = dots.size >= 2

    fun add(x: Float, y: Float, time: Long) {
        released = null
        if (dots.size == 256) dots.removeFirst()
        dots.addLast(Dot(x, y, time))
    }
    fun clear() { dots.clear(); released = null }
    fun release(now: Long = SystemClock.uptimeMillis()) { released = now }

    fun draw(canvas: Canvas, color: Int, unit: Float, style: TrailStyle, now: Long = SystemClock.uptimeMillis()): Boolean {
        if (style == TrailStyle.OFF || dots.size < 2) return false
        val soft = style == TrailStyle.SOFT
        val duration = if (soft) MAX_FADE_MILLIS else 180L
        val fade = released?.let { (1f - (now - it) / duration.toFloat()).coerceIn(0f, 1f) } ?: 1f
        if (fade == 0f) { clear(); return false }
        val end = dots.last()
        val startIndex = dots.indexOfFirst { it.time >= end.time - (if (soft) 650 else 280) }
        if (startIndex == -1 || startIndex == dots.lastIndex) return false
        val first = dots[startIndex]
        path.rewind()
        path.moveTo(first.x, first.y)
        for (n in startIndex + 1 until dots.lastIndex) {
            val a = dots[n]
            val b = dots[n + 1]
            path.quadTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2)
        }
        path.lineTo(end.x, end.y)
        measure.setPath(path, false)
        val length = measure.length
        // A pause can trim the moving part of the path, leaving only release jitter.
        if (length < 2 * TIP_RADIUS * unit) return false
        if (soft) drawSoft(canvas, color, unit, fade * fade, length) else drawClassic(canvas, first, end, color, unit, fade)
        return released != null
    }

    private fun drawClassic(canvas: Canvas, first: Dot, end: Dot, color: Int, unit: Float, fade: Float) {
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        for (i in CLASSIC_WIDTHS.indices) {
            paint.strokeWidth = CLASSIC_WIDTHS[i] * unit
            paint.shader = LinearGradient(first.x, first.y, end.x + .01f, end.y + .01f,
                color and 0x00ffffff, tint(color, CLASSIC_ALPHA[i] * fade), Shader.TileMode.CLAMP)
            canvas.drawPath(path, paint)
        }
        paint.shader = null
    }

    private fun drawSoft(canvas: Canvas, color: Int, unit: Float, fade: Float, length: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        val transparent = color and 0x00ffffff
        val count = ceil(length / (5 * unit)).toInt().coerceIn(8, SAMPLES - 1)
        for (i in 0..count) {
            val t = i.toFloat() / count
            if (!measure.getPosTan(length * t, position, tangent)) return
            val radius = (.25f + (TIP_RADIUS - .25f) * t.pow(1.25f)) * unit
            val alpha = TIP_ALPHA * t.pow(.6f) * fade
            for (j in 0..3) {
                val offset = radius * when (j) { 0 -> -FEATHER; 1 -> -1f; 2 -> 1f; else -> FEATHER }
                val vertex = 4 * i + j
                vertices[vertex * 2] = position[0] - tangent[1] * offset
                vertices[vertex * 2 + 1] = position[1] + tangent[0] * offset
                colors[vertex] = if (j == 0 || j == 3) transparent else tint(color, alpha)
            }
        }
        if (Build.VERSION.SDK_INT >= 29 || !canvas.isHardwareAccelerated) {
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, (count + 1) * 8, vertices, 0, null, 0,
                colors, 0, indices, 0, count * 18, paint)
        } else {
            // Hardware meshes were introduced in Android 10. Older canvases use a single soft stroke.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * TIP_RADIUS * unit
            paint.color = tint(color, 170f * fade)
            canvas.drawPath(path, paint)
            return
        }
        val outer = TIP_RADIUS * unit * FEATHER
        val tip = tint(color, TIP_ALPHA * fade)
        paint.shader = RadialGradient(0f, 0f, outer, intArrayOf(tip, tip, transparent),
            floatArrayOf(0f, 1f / FEATHER, 1f), Shader.TileMode.CLAMP)
        canvas.save()
        canvas.translate(position[0], position[1])
        canvas.rotate(Math.toDegrees(atan2(tangent[1], tangent[0]).toDouble()).toFloat())
        canvas.clipRect(0f, -outer, outer, outer)
        canvas.drawCircle(0f, 0f, outer, paint)
        canvas.restore()
        paint.shader = null
    }

    private fun tint(color: Int, alpha: Float) = (alpha.toInt().coerceIn(0, 255) shl 24) or (color and 0x00ffffff)

    companion object {
        const val MAX_FADE_MILLIS = 350L
        private const val SAMPLES = 65
        private const val TIP_RADIUS = 4.65f
        private const val TIP_ALPHA = 244f
        private const val FEATHER = 1.28f
        private val CLASSIC_WIDTHS = floatArrayOf(16f, 8f, 2.6f)
        private val CLASSIC_ALPHA = floatArrayOf(22f, 125f, 215f)
    }
}
