package ru.govorun.keyboard.ui

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.R

/** A small action menu above the emoji. The input field keeps focus. */
internal class KeyboardEmojiPinPopup(private val source: View, private val toggle: (String) -> Unit) {
    private var window: PopupWindow? = null

    fun show(key: KeyArea, pinned: Boolean) {
        dismiss()
        if (!source.isAttachedToWindow) return
        val context = source.context
        val palette = Appearance.palette(context)
        val density = source.resources.displayMetrics.density
        val padding = (12 * density).roundToInt()
        val height = (48 * density).roundToInt()
        val option = TextView(context).apply {
            text = if (pinned) "Открепить" else "Закрепить"
            typeface = KeyboardTypography.typeface(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.text)
            gravity = Gravity.CENTER
            setPadding(padding, 0, padding, 0)
            compoundDrawablePadding = (6 * density).roundToInt()
            setCompoundDrawablesRelativeWithIntrinsicBounds(context.getDrawable(R.drawable.ic_emoji_pin)?.mutate()?.apply {
                setTint(palette.text)
            }, null, null, null)
            setOnClickListener { dismiss(); toggle(key.value) }
            measure(View.MeasureSpec.makeMeasureSpec(source.width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        }
        val width = option.measuredWidth
        val popup = PopupWindow(option, width, height, false).apply {
            setBackgroundDrawable(Appearance.background(palette.key, 12 * density))
            elevation = 8 * density
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
            isOutsideTouchable = true
            setOnDismissListener { window = null }
        }
        val location = IntArray(2).also(source::getLocationOnScreen)
        val x = location[0] + (key.rect.centerX() - width / 2f).roundToInt().coerceIn(0, (source.width - width).coerceAtLeast(0))
        val y = (location[1] + key.rect.top - height - 4 * density).roundToInt().coerceAtLeast(0)
        window = popup
        try { popup.showAtLocation(source, Gravity.TOP or Gravity.LEFT, x, y) }
        catch (_: WindowManager.BadTokenException) { dismiss() }
    }

    fun dismiss() { window?.dismiss(); window = null }
}
