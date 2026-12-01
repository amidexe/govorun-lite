// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.ui

import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.PopupWindow
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.R

/** The same non-focusable IME subwindow as symbol alternates; no overlay permission. */
internal class KeyboardDeletePopup(private val source: View, private val clear: () -> Unit) {
    private var window: PopupWindow? = null
    private var button: ImageButton? = null
    private var hovered = false

    fun show(anchor: RectF) {
        dismiss()
        if (!source.isAttachedToWindow) return
        val d = source.resources.displayMetrics.density
        val size = (48 * d).roundToInt()
        val p = Appearance.palette(source.context)
        val option = KeyboardIcons.button(source.context, R.drawable.ic_clear_all, "Очистить всё") {
            dismiss(); clear()
        }.apply { background = Appearance.background(p.key, 12 * d) }
        val popup = PopupWindow(option, size, size, false).apply {
            setBackgroundDrawable(Appearance.background(p.key, 12 * d))
            elevation = 8 * d
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
            isOutsideTouchable = false
            isTouchable = false
        }
        val location = IntArray(2)
        source.getLocationOnScreen(location)
        val screenWidth = source.resources.displayMetrics.widthPixels
        val x = (location[0] + anchor.centerX() - size / 2f).roundToInt()
            .coerceIn(0, (screenWidth - size).coerceAtLeast(0))
        val y = (location[1] + anchor.top - size - 4 * d).roundToInt().coerceAtLeast(0)
        window = popup; button = option
        try { popup.showAtLocation(source, Gravity.TOP or Gravity.LEFT, x, y) }
        catch (_: WindowManager.BadTokenException) { dismiss() }
    }

    fun move(x: Float, y: Float) {
        val target = button ?: return
        val sourceLocation = IntArray(2); source.getLocationOnScreen(sourceLocation)
        val targetLocation = IntArray(2); target.getLocationOnScreen(targetLocation)
        hovered = sourceLocation[0] + x >= targetLocation[0] &&
            sourceLocation[0] + x < targetLocation[0] + target.width &&
            sourceLocation[1] + y >= targetLocation[1] &&
            sourceLocation[1] + y < targetLocation[1] + target.height
        val p = Appearance.palette(source.context)
        target.background = Appearance.background(if (hovered) p.pressed else p.key,
            12 * source.resources.displayMetrics.density)
        target.isSelected = hovered
    }

    fun finish(x: Float, y: Float) {
        move(x, y)
        val apply = hovered
        dismiss()
        if (apply) clear()
    }

    fun dismiss() {
        window?.dismiss(); window = null; button = null; hovered = false
    }

}
