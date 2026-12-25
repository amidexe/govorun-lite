// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.ui

import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.R

/** The same non-focusable IME subwindow as symbol alternates; no overlay permission. */
internal class KeyboardDeletePopup(
    private val source: View,
    private val label: String? = null,
    private val clear: () -> Unit,
) {
    private var window: PopupWindow? = null
    private var button: View? = null
    var hovered = false
        private set
    private var clearTarget: ClearTarget? = null
    private var clearRadius = 0f
    private lateinit var colors: KeyboardOverlayStyle

    fun show(anchor: RectF): Boolean {
        dismiss()
        if (!source.isAttachedToWindow) return false
        val d = source.resources.displayMetrics.density
        val size = (48 * d).roundToInt()
        val p = Appearance.palette(source.context)
        val option = if (label == null) {
            KeyboardIcons.button(source.context, R.drawable.ic_clear_all, "Очистить всё") {
                dismiss(); clear()
            }
        } else {
            TextView(source.context).apply {
                text = label
                typeface = KeyboardTypography.interfaceTypeface(context)
                textSize = KeyboardWindows.LABEL_SP
                setTextColor(p.text)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                val padding = (12 * d).roundToInt()
                val side = (20 * d).roundToInt()
                setPaddingRelative(padding, 0, padding, 0)
                compoundDrawablePadding = (8 * d).roundToInt()
                val icon = context.getDrawable(R.drawable.ic_record_trash)?.mutate()?.apply {
                    setBounds(0, 0, side, side)
                    setTint(p.text)
                }
                setCompoundDrawablesRelative(icon, null, null, null)
            }
        }
        colors = KeyboardOverlayStyle.resolve(source.context, p)
        option.background = null
        val screenWidth = source.resources.displayMetrics.widthPixels
        val width = if (label == null) size else {
            option.measure(View.MeasureSpec.makeMeasureSpec(screenWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
            option.measuredWidth
        }
        val popup = KeyboardWindows.gesture(option, width, size, colors, touchable = false)
        val location = IntArray(2)
        source.getLocationOnScreen(location)
        val x = (location[0] + anchor.centerX() - width / 2f).roundToInt()
            .coerceIn(0, (screenWidth - width).coerceAtLeast(0))
        val y = (location[1] + anchor.top - size - 4 * d).roundToInt().coerceAtLeast(0)
        if (label == null) {
            // Use the key column as well as the visible circle. The first MOVE can
            // arrive before PopupWindow has laid out its child. Keep source coordinates.
            val left = (x - location[0]).toFloat()
            val top = (y - location[1]).toFloat()
            clearRadius = KeyboardOverlayStyle.radius(d, width, size)
            clearTarget = ClearTarget(minOf(anchor.left, left), maxOf(anchor.right, left + width),
                minOf(anchor.top - anchor.height(), top), anchor.top)
        }
        window = popup; button = option
        try { popup.showAtLocation(source, Gravity.TOP or Gravity.LEFT, x, y) }
        catch (_: WindowManager.BadTokenException) { dismiss() }
        return popup.isShowing
    }

    private val location = IntArray(2)

    fun move(x: Float, y: Float) {
        val area = clearTarget
        if (area != null) {
            val target = button as? ImageButton ?: return
            val over = area.contains(x, y)
            if (over == hovered) return
            hovered = over
            KeyboardIcons.tintHeaderButton(target, if (over) colors.onSelection else colors.text)
            target.isSelected = over
            if (over) target.background = Appearance.background(colors.selection, clearRadius)
        } else {
            source.getLocationOnScreen(location)
            moveOnScreen(location[0] + x, location[1] + y)
        }
    }

    fun moveOnScreen(x: Float, y: Float) {
        val target = button ?: return
        target.getLocationOnScreen(location)
        val over = x >= location[0] && x < location[0] + target.width &&
            y >= location[1] && y < location[1] + target.height
        if (over == hovered) return
        hovered = over
        val p = Appearance.palette(source.context)
        target.background = if (hovered) KeyboardOverlayStyle.resolve(source.context, p)
            .background(source.resources.displayMetrics.density, target.width, target.height, pressed = true) else null
        target.isSelected = hovered
    }

    fun finish(x: Float, y: Float) {
        // A release alone must never start and confirm a destructive selection.
        if (hovered) move(x, y)
        commitSelection()
    }

    fun finishOnScreen(x: Float, y: Float): Boolean {
        moveOnScreen(x, y)
        return commitSelection()
    }

    private fun commitSelection(): Boolean {
        val apply = hovered && window?.isShowing == true && source.isAttachedToWindow
        dismiss()
        if (apply) clear()
        return apply
    }

    fun dismiss() {
        window?.dismiss(); window = null; button = null; hovered = false; clearTarget = null
    }

}

internal class ClearTarget(private val left: Float, private val right: Float, private val top: Float, private val bottom: Float) {
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}
