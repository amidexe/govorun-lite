// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.widget.ImageButton
import android.widget.ImageView
import com.product.ui.ProductTokens
import ru.govorun.keyboard.ui.KeyboardOverlayStyle
import ru.govorun.keyboard.ui.KeyboardOverlayBackground
import kotlin.math.roundToInt

/** Slot widths belong to the layout. Never scale the artwork to fill a wider touch target. */
internal open class KeyboardHeaderButton(context: Context) : ImageButton(context) {
    init { scaleType = ImageView.ScaleType.FIT_CENTER }

    // Use the same whole-pixel size for the drawable, its label and the pill's measured width.
    private val captionIconPx: Int
        get() = (ProductTokens.Size.ActiveIcon.value * resources.displayMetrics.density).roundToInt()

    // Keep the original action and gesture target, including the clipboard timestamp check.
    private var caption: String? = null
    private var captionPaint: Paint? = null
    private var captionStyle: KeyboardOverlayStyle? = null
    private var captionBackground: KeyboardOverlayBackground? = null

    fun labelWidth(text: String, style: KeyboardOverlayStyle): Int {
        val density = resources.displayMetrics.density
        val paint = captionPaint ?: Paint(Paint.ANTI_ALIAS_FLAG).also { captionPaint = it }
        paint.textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        paint.typeface = KeyboardTypography.interfaceTypeface(context)
        paint.color = style.text
        captionStyle = style
        // 12dp at each edge, icon, then 6dp before the label.
        return (paint.measureText(text) + 30f * density).roundToInt() + captionIconPx
    }

    fun labelFitsHeight(height: Int): Boolean = captionPaint?.let { it.descent() - it.ascent() <= minOf(height.toFloat(), 34f * resources.displayMetrics.density) } == true

    fun setCaption(text: String?) {
        if (caption != text) {
            val modeChanged = (caption == null) != (text == null)
            caption = text
            if (modeChanged && width > 0) centerHeaderIcon()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val label = caption
        val paint = captionPaint
        if (label == null || paint == null) return super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val radius = minOf(height / 2f, KeyboardOverlayStyle.ACTION_HEIGHT_DP * d / 2f)
        val center = height / 2f
        val style = captionStyle ?: return
        val shape = captionBackground ?: KeyboardOverlayBackground().also { captionBackground = it }
        shape.draw(canvas, style, d, width, (radius * 2).roundToInt(), 0f, center - radius, down = isPressed)
        val icon = captionIconPx
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val offset = (width - icon) * .5f - 12f * d
        canvas.save()
        canvas.translate(if (rtl) offset else -offset, 0f)
        super.onDraw(canvas)
        canvas.restore()
        val labelSpace = width - icon - 30f * d
        val start = if (rtl) 12f * d else icon + 18f * d
        val x = start + (labelSpace - paint.measureText(label)) / 2f
        canvas.drawText(label, x, center - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    final override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centerHeaderIcon()
    }

    private fun centerHeaderIcon() {
        val target = if (caption == null)
            (ProductTokens.Size.KeyboardToolbarIcon.value * resources.displayMetrics.density).roundToInt()
        else captionIconPx
        val side = minOf(target, width, height)
        val left = (width - side) / 2
        val top = (height - side) / 2
        setPadding(left, top, width - side - left, height - side - top)
    }
}

/** Phosphor action icons share a square viewport; the key hit area can have any width. */
class KeyboardIcons(private val context: Context) {
    private val cache = HashMap<Int, Drawable>()
    fun draw(canvas: Canvas, resource: Int, bounds: RectF, color: Int, size: Float) {
        if (bounds.width() <= 0f || bounds.height() <= 0f) return
        val icon = cache.getOrPut(resource) { context.getDrawable(resource)!!.mutate() }
        val side = minOf(size, bounds.width(), bounds.height()).roundToInt().coerceAtLeast(1)
        val left = (bounds.centerX() - side / 2f).roundToInt()
        val top = (bounds.centerY() - side / 2f).roundToInt()
        icon.setTint(color)
        icon.setBounds(left, top, left + side, top + side)
        icon.draw(canvas)
    }
    companion object {
        const val KEY_SIZE = 26f
        fun resource(key: String, upper: Boolean = false, capsLocked: Boolean = false): Int? = when (key) {
            "⌫" -> R.drawable.ic_backspace
            TABLET_CAPS_LOCK -> R.drawable.ic_caps_lock
            "⇧" -> when {
                capsLocked -> R.drawable.ic_caps_lock
                upper -> R.drawable.ic_shift_active
                else -> R.drawable.ic_shift
            }
            "↵" -> R.drawable.ic_enter
            "Язык" -> R.drawable.ic_language
            "Эмодзи" -> R.drawable.ic_keyboard_smiley
            else -> null
        }
        fun headerButton(context: Context, resource: Int, label: String, action: () -> Unit): ImageButton =
            actionButton(context, resource, label, action)

        internal fun actionButton(context: Context, resource: Int, label: String, action: () -> Unit) =
            KeyboardHeaderButton(context).apply {
                setImageResource(resource)
                contentDescription = label
                setOnClickListener { action() }
                colorButton(this, Appearance.palette(context), false)
            }

        fun button(context: Context, resource: Int, label: String, action: () -> Unit) = ImageButton(context).apply {
            setImageResource(resource); contentDescription = label
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            val d = context.resources.displayMetrics.density
            setPadding((10*d).toInt(), (10*d).toInt(), (10*d).toInt(), (10*d).toInt())
            setOnClickListener { action() }; colorButton(this, Appearance.palette(context), false)
        }
        fun colorButton(button: ImageButton, palette: Palette, prominent: Boolean) {
            button.imageTintList = ColorStateList.valueOf(if (prominent) palette.onAccent else palette.text)
            button.background = RippleDrawable(ColorStateList.valueOf(palette.pressed),
                Appearance.background(if (prominent) palette.accent else palette.background, 100f), null)
        }
        fun tintHeaderButton(button: ImageButton, ink: Int) {
            button.background = null
            button.imageTintList = ColorStateList.valueOf(ink)
        }
    }
}
