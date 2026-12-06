// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

internal class KeyboardQuickPasteButton(context: Context, paste: (Long) -> Unit, dismiss: (Long) -> Unit) : ImageButton(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private var offer: Long? = null
    private var colors: Palette? = null
    private var slotAvailable = false
    private var touched: Long? = null

    init {
        visibility = INVISIBLE
        isFocusable = true
        setImageResource(R.drawable.ic_keyboard_clipboard)
        scaleType = ImageView.ScaleType.FIT_CENTER
        val inset = dp(11)
        setPadding(inset, inset, inset, inset)
        setOnClickListener {
            offer?.takeIf { touched == null || touched == it }?.let { paste(it) }
            touched = null
        }
        setOnLongClickListener {
            val current = offer
            if (current == null || (touched != null && touched != current)) false else {
                dismiss(current)
                true
            }
        }
        androidx.core.view.ViewCompat.replaceAccessibilityAction(this,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            context.getString(R.string.keyboard_quick_paste_hide)) { view, _ -> view.performLongClick() }
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touched = offer
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) touched = null
        if (event.actionMasked == MotionEvent.ACTION_UP && touched != offer) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.onTouchEvent(cancel)
            cancel.recycle()
            touched = null
            return true
        }
        return super.onTouchEvent(event)
    }

    fun updateSlotAvailability(available: Boolean) {
        slotAvailable = available
        updateVisibility()
    }

    private fun updateVisibility() {
        val show = slotAvailable && offer != null
        visibility = if (show) VISIBLE else INVISIBLE
        contentDescription = if (show) context.getString(R.string.keyboard_quick_paste) else null
    }

    fun bind(value: Long?, palette: Palette) {
        offer = value
        updateVisibility()
        if (colors != palette) {
            colors = palette
            imageTintList = ColorStateList.valueOf(palette.muted)
            val mask = Appearance.background(Color.WHITE, dp(16).toFloat())
            background = RippleDrawable(ColorStateList.valueOf(palette.pressed), null, mask)
        }
    }
}
