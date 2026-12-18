// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.compose.ui.unit.dp
import com.product.ui.ProductTokens
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.R

/** Keep an icon and its touch target when increased font size leaves too little room for its label. */
internal fun KeyboardToolViews.clipboardAction(icon: Int, label: Int, click: () -> Unit): View {
    val ink = palette.muted
    val glyphSize = px(ProductTokens.Size.TopBarActionIcon)
    val caption = text(context.getString(label), KeyboardTypography.PANEL_LABEL_SP).apply {
        setSingleLine()
        setTextColor(ink)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val space = px(ProductTokens.Spacing.Md)
    return object : LinearLayout(context) {
        override fun onMeasure(w: Int, h: Int) {
            val available = MeasureSpec.getSize(w) - paddingLeft - paddingRight - glyphSize - space
            caption.visibility = if (caption.paint.measureText(caption.text.toString()) <= available) VISIBLE else GONE
            super.onMeasure(w, h)
        }
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = Button::class.java.name
        }
    }.apply {
        gravity = Gravity.CENTER
        val verticalInset = ((touch - px(KeyboardOverlayStyle.ACTION_HEIGHT_DP.dp)) / 2).coerceAtLeast(0)
        val face = overlay().ripple(Appearance.background(Color.TRANSPARENT, touch / 2f))
        background = InsetDrawable(face, 0, verticalInset, 0, verticalInset)
        setPaddingRelative(space, 0, space, 0)
        isFocusable = true
        tooltipText = caption.text
        contentDescription = caption.text
        addView(ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(ink)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(glyphSize, glyphSize))
        addView(caption, LinearLayout.LayoutParams(-2, -2).apply { marginStart = space })
        setOnClickListener { click() }
    }
}

internal fun KeyboardToolViews.clipboardInvitation(enable: () -> Unit): View =
    column().apply {
        gravity = Gravity.CENTER
        setPaddingRelative(inset, gap, inset, gap)
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_keyboard_clipboard)
            setColorFilter(palette.muted)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(32.dp), px(32.dp)))
        addView(text(context.getString(R.string.keyboard_clipboard_history_off), 17f).apply {
            gravity = Gravity.CENTER
            setAccessibilityHeading(true)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        addView(text(context.getString(R.string.keyboard_clipboard_history_hint), 14f).apply {
            gravity = Gravity.CENTER
            setTextColor(palette.muted)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(ProductTokens.Spacing.Xs); bottomMargin = gap })
        addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = context.getString(R.string.keyboard_clipboard_enable_history)
            typeface = this@clipboardInvitation.typeface
            setAllCaps(false)
            minimumHeight = touch
            setTextColor(palette.text)
            setPaddingRelative(inset, 0, inset, 0)
            val style = overlay()
            background = style.ripple(style.background(resources.displayMetrics.density, touch, touch))
            setOnClickListener { enable() }
        }, LinearLayout.LayoutParams(-2, -2))
    }
