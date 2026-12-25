// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R
import kotlin.math.roundToInt

internal class FloatingKeyControls(
    context: Context, dock: () -> Unit, reset: () -> Unit, mark: () -> Unit,
    resize: (Boolean) -> Unit,
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    val target = (48f * d).roundToInt()
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val arc = RectF()
    private val pin = KeyboardIcons.headerButton(context, R.drawable.ic_keyboard_dock,
        context.getString(R.string.keyboard_dock_keys), dock)
    private val restore = KeyboardIcons.headerButton(context, R.drawable.ic_keyboard_reset,
        context.getString(R.string.keyboard_reset_keys), reset)
    private val grip = object : TextView(context) {
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            if (text.isNotEmpty()) return super.onDraw(canvas)
            bar.color = currentTextColor
            val radius = 2f * d
            val length = minOf(width * .36f, 64f * d) / 2
            canvas.drawRoundRect(width / 2f - length, height / 2f - radius,
                width / 2f + length, height / 2f + radius, radius, radius, bar)
        }
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isScrollable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                resize(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                return true
            }
            return super.performAccessibilityAction(action, arguments)
        }
    }.apply {
        contentDescription = context.getString(R.string.keyboard_move_keys)
        gravity = Gravity.CENTER
        typeface = KeyboardTypography.typeface(context)
        textSize = 12f
        setOnClickListener { mark() }
    }

    init {
        orientation = HORIZONTAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        setPadding((4 * d).roundToInt(), 0, (4 * d).roundToInt(), 0)
        addView(pin, LayoutParams(target, -1))
        addView(grip, LayoutParams(0, -1, 1f))
        addView(restore, LayoutParams(target, -1))
    }

    fun colors(palette: Palette) {
        val style = KeyboardOverlayStyle.resolve(context, palette)
        val ink = style.supportingText
        KeyboardIcons.tintHeaderButton(pin, ink)
        KeyboardIcons.tintHeaderButton(restore, ink)
        grip.setTextColor(ink)
        cornerPaint.color = style.text
    }

    fun moving(x: Float) = x >= grip.left && x < grip.right

    fun editing(edit: Boolean) {
        restore.visibility = if (edit) VISIBLE else INVISIBLE
    }

    fun docking(value: Boolean) {
        grip.text = if (value) context.getString(R.string.keyboard_release_dock) else ""
    }

    fun corners(canvas: Canvas, box: FloatingBox) {
        val offset = 4f * d
        val diameter = 26f * d
        val left = box.left - offset
        val top = box.top - offset
        val right = box.right + offset - diameter
        val bottom = box.bottom + offset - diameter
        arc.set(left, top, left + diameter, top + diameter)
        canvas.drawArc(arc, 180f, 90f, false, cornerPaint)
        arc.offsetTo(right, top)
        canvas.drawArc(arc, 270f, 90f, false, cornerPaint)
        arc.offsetTo(right, bottom)
        canvas.drawArc(arc, 0f, 90f, false, cornerPaint)
        arc.offsetTo(left, bottom)
        canvas.drawArc(arc, 90f, 90f, false, cornerPaint)
    }
}
