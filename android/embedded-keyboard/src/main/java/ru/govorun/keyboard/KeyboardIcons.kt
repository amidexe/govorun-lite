// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.widget.ImageButton
import kotlin.math.roundToInt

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
            object : ImageButton(context) {
                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    val side = minOf((com.product.ui.ProductTokens.Size.KeyboardToolbarIcon.value *
                        resources.displayMetrics.density).roundToInt(), w, h)
                    val left = (w - side) / 2
                    val top = (h - side) / 2
                    setPadding(left, top, w - side - left, h - side - top)
                }
            }.apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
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
