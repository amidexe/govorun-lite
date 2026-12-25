package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.animation.PathInterpolator
import androidx.annotation.RequiresApi
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import ru.govorun.keyboard.Palette

internal const val KEY_RECORDING_EFFECT = "recording_effect"
internal const val KEYBOARD_HAZE_FRAME_DELAY_MS = 32L
private const val LIGHT_RECORDING_SURFACE_LUMINANCE = .4f

internal enum class RecordingHaze(val key: String, val label: String, val strength: Float) {
    OFF("bird", "Выключена", 0f),
    WEAK("haze", "Слабая", .5f),
    MAXIMUM("bright", "Максимальная", 1f),
}

internal fun SharedPreferences.recordingHaze(): RecordingHaze {
    val key = getString(KEY_RECORDING_EFFECT, null)
    return RecordingHaze.entries.firstOrNull { it.key == key } ?: RecordingHaze.MAXIMUM
}

internal fun SharedPreferences.Editor.setRecordingHaze(level: RecordingHaze) =
    putString(KEY_RECORDING_EFFECT, level.key)

/** Separate the toolbar from the key area with a tone from the keyboard palette. */
internal fun keyboardToolbarTint(palette: Palette, contours: Boolean): Int =
    if (contours || palette.background == Color.BLACK) Color.TRANSPARENT else ColorUtils.setAlphaComponent(palette.text, 24)

internal fun keyboardRecordingSurface(start: Int, end: Int?, foreground: Int, tint: Int): Int {
    val first = ColorUtils.compositeColors(tint, start)
    val last = end?.let { ColorUtils.compositeColors(tint, it) } ?: return first
    return if (ColorUtils.calculateContrast(foreground, last) < ColorUtils.calculateContrast(foreground, first)) last else first
}

internal fun keyboardRecordingHazeColor(palette: Palette, light: Boolean): Int {
    palette.recordingHazeColor?.let { return it }
    val accent = palette.accent
    if (!palette.coloredContrast && !light) return accent
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(accent, hsl)
    if (palette.coloredContrast) {
        // Keep the accent hue visible after blending with the neutral background.
        hsl[1] = hsl[1].coerceAtLeast(.50f)
        hsl[2] = .52f
    } else {
        // A light Enter color on a light surface needs more tonal distance to show the wave.
        hsl[2] = (hsl[2] - .19f).coerceAtLeast(minOf(.30f, hsl[2]))
    }
    return ColorUtils.HSLToColor(hsl)
}

internal class KeyboardRecordingLight(private val invalidate: () -> Unit) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val bounds = RectF()
    private val above = RectF()
    private val clip = Path()
    private val easing = PathInterpolator(.25f, 0f, .2f, 1f)
    private var haze: KeyboardHazeShader? = null
    private var wash: LinearGradient? = null
    private var wideWash: Shader? = null
    private var style: Style? = null
    private var radius = 0f
    private var waveColor = Color.TRANSPARENT
    private var maximumAlpha = 0
    private var visible = false
    private var startedAt: Long? = null
    private var speechActive = false
    private var speechFrom = 0f
    private var speechAt = 0L

    data class Style(val palette: Palette, val surface: Int, val foreground: Int, val birdInk: Int, val haze: RecordingHaze)

    fun render(visible: Boolean, next: Style, now: Long, listening: Boolean = visible): Int {
        val styleChanged = style != next
        if (styleChanged) {
            style = next
            val light = Color.luminance(next.surface) >= LIGHT_RECORDING_SURFACE_LUMINANCE
            waveColor = keyboardRecordingHazeColor(next.palette, light)
            val transparent = ColorUtils.setAlphaComponent(waveColor, 0)
            val colors = intArrayOf(transparent, waveColor, transparent)
            wash = LinearGradient(0f, -1f, 0f, 1f, colors, null, Shader.TileMode.CLAMP)
            wideWash = ComposeShader(
                LinearGradient(0f, -1f, 0f, 1f, colors, null, Shader.TileMode.CLAMP),
                LinearGradient(-1f, 0f, 1f, 0f,
                    intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.TRANSPARENT), null, Shader.TileMode.CLAMP),
                PorterDuff.Mode.DST_IN,
            )
            val birdContrast = minOf(3.0, ColorUtils.calculateContrast(next.birdInk, next.surface))
            var safeAlpha = when {
                next.palette.coloredContrast -> 156
                light -> 255
                else -> 220
            }
            while (safeAlpha > 0) {
                val peak = blend(next.surface, safeAlpha)
                if (ColorUtils.calculateContrast(next.foreground, peak) >= 4.5 &&
                    ColorUtils.calculateContrast(next.birdInk, peak) >= birdContrast) break
                safeAlpha--
            }
            // Both brightness levels use the same theme-specific contrast limit.
            val baseline = if (light) .10f else .33f
            maximumAlpha = (safeAlpha * (baseline + (1f - baseline) * next.haze.strength)).roundToInt()
        }
        if (visible && Build.VERSION.SDK_INT >= 33) {
            val cached = haze
            if (cached == null) haze = KeyboardHazeShader().apply { setColor(waveColor, maximumAlpha / 255f) }
            else if (styleChanged || !this.visible) cached.setColor(waveColor, maximumAlpha / 255f)
        }
        if (!visible && this.visible) reset()
        if (visible && listening && startedAt == null) startedAt = now
        this.visible = visible
        return if (visible) blend(next.surface, maximumAlpha) else next.surface
    }

    private fun blend(surface: Int, alpha: Int) =
        ColorUtils.compositeColors(ColorUtils.setAlphaComponent(waveColor, alpha), surface)

    fun layout(width: Float, top: Float, height: Float, radius: Float, extendHalo: Boolean = false) {
        bounds.set(0f, top, width, top + height)
        if (extendHalo) above.set(0f, top - height * .55f, width, top) else above.setEmpty()
        this.radius = radius
        clip.reset()
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
    }

    fun setSpeechActive(active: Boolean, now: Long) {
        if (startedAt == null || speechActive == active) return
        speechFrom = speechLevel(now)
        speechAt = now
        speechActive = active
        invalidate()
    }

    private fun speechLevel(now: Long): Float {
        val target = if (speechActive) 1f else 0f
        val duration = if (speechActive) 440f else 950f
        val fraction = easing.getInterpolation(((now - speechAt) / duration).coerceIn(0f, 1f))
        return speechFrom + (target - speechFrom) * fraction
    }

    /** Returns whether the recording surface needs another frame. */
    fun draw(canvas: Canvas, birdX: Float, centerY: Float, now: Long): Boolean {
        if (!visible || maximumAlpha == 0 || bounds.isEmpty) return false
        val start = startedAt
        val motion = start != null && ValueAnimator.areAnimatorsEnabled()
        val elapsed = (now - (start ?: now)).coerceAtLeast(0)
        val phase = if (motion) ((elapsed % 5_800) * 2 * PI / 5_800).toFloat() else 0f
        val voice = if (motion) speechLevel(now) else 0f
        val renderer = haze
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated && renderer != null) {
            renderer.draw(canvas, bounds, above, radius, birdX, centerY, phase, voice)
        } else {
            val saved = canvas.save()
            canvas.clipPath(clip)
            val height = bounds.height()
            val drift = sin(phase)
            val alpha = maximumAlpha.toFloat()
            paint.shader = null
            paint.color = waveColor
            paint.alpha = (alpha * .12f).roundToInt()
            canvas.drawRect(bounds, paint)
            drawGradient(canvas, wash, 1f, height * (.60f + .18f * voice), birdX, centerY + height * .10f * drift,
                alpha * (.43f + .035f * voice), drift * .26f * height / bounds.width())
            drawGradient(canvas, wideWash, height * 1.28f, height * (.90f + .13f * voice),
                birdX, centerY, alpha * .44f)
            canvas.restoreToCount(saved)
            if (!above.isEmpty) canvas.drawRect(above, paint)
        }
        return motion
    }

    private fun drawGradient(canvas: Canvas, shader: Shader?, width: Float, height: Float, x: Float, y: Float,
        alpha: Float, tilt: Float = 0f) {
        matrix.setScale(width, height)
        matrix.postSkew(0f, tilt)
        matrix.postTranslate(x, y)
        shader?.setLocalMatrix(matrix)
        paint.shader = shader
        paint.alpha = alpha.roundToInt()
        canvas.drawRect(bounds, paint)
    }

    fun reset() {
        visible = false
        startedAt = null
        speechActive = false
        speechFrom = 0f
        speechAt = 0L
    }
}

/** Soft wash across the whole panel, joined to the highlight around the bird. */
@RequiresApi(33)
private class KeyboardHazeShader {
    private val shader = RuntimeShader(
        """
        uniform float4 panel;
        uniform float2 bird;
        uniform float2 motion;
        layout(color) uniform half4 tint;
        uniform float maximum;

        float mist(float distance, float inner, float outer) {
            return 1.0 - smoothstep(inner, outer, abs(distance));
        }

        half4 main(float2 pixel) {
            float2 offset = pixel - bird;
            float2 local = offset / panel.w;
            float reach = max(bird.x - panel.x, panel.x + panel.z - bird.x);
            float travel = abs(offset.x) / max(panel.w, reach);
            float drift = sin(motion.x - 5.0 * travel);
            float follow = smoothstep(0.04, 0.72, abs(local.x));
            float center = follow * (0.225 + 0.045 * motion.y) * drift;
            float ambient = 0.12 + 0.10 * mist(local.y, 0.0, 0.72);
            float expansion = 1.0 - smoothstep(0.06, 1.28, abs(local.x));
            float width = 0.52 + 0.18 * motion.y + 0.33 * expansion;
            float gain = mix(0.40 + 0.05 * drift + 0.035 * motion.y, 0.74, expansion);
            float wave = mist(local.y - center, 0.02, width) * gain;
            float visibility = 1.0;
            if (pixel.y < panel.y) {
                float above = (panel.y - pixel.y) / panel.w;
                visibility = expansion * (1.0 - smoothstep(0.0, 0.55, above));
            }
            float glow = maximum * (ambient + wave) * visibility;
            return half4(tint.rgb * half(glow), half(glow));
        }
        """.trimIndent()
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@KeyboardHazeShader.shader }

    fun setColor(tint: Int, maximum: Float) {
        shader.setColorUniform("tint", tint)
        shader.setFloatUniform("maximum", maximum)
    }

    fun draw(canvas: Canvas, panel: RectF, above: RectF, radius: Float, x: Float, y: Float, phase: Float, speech: Float) {
        shader.setFloatUniform("panel", panel.left, panel.top, panel.width(), panel.height())
        shader.setFloatUniform("bird", x, y)
        shader.setFloatUniform("motion", phase, speech)
        if (!above.isEmpty) canvas.drawRect(above, paint)
        canvas.drawRoundRect(panel, radius, radius, paint)
    }
}
