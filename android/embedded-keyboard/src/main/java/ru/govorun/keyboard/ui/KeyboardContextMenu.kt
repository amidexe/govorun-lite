// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.product.ui.ProductTokens
import ru.govorun.keyboard.KeyboardTypography

/** A menu in the IME's own hierarchy keeps focus, the current editor and the scrolled grid intact. */
internal fun KeyboardToolViews.contextMenu(
    host: View, anchor: Rect, items: List<View>, dismiss: () -> Unit,
): View? {
    val inset = px(ProductTokens.Spacing.Sm)
    val availableWidth = host.width - 2 * inset
    val availableHeight = host.height - 2 * inset
    if (items.isEmpty() || availableWidth <= 0 || availableHeight <= 0) return null
    val colors = overlay()
    val single = items.size == 1
    val density = context.resources.displayMetrics.density
    val stack = column().apply {
        if (!single) setPadding(inset, 2 * inset, inset, 2 * inset)
        for (item in items) addView(item, LinearLayout.LayoutParams(-1, -2))
    }
    val maxWidth = minOf(px(196.dp), availableWidth)
    stack.measure(View.MeasureSpec.makeMeasureSpec(maxWidth,
        if (single) View.MeasureSpec.AT_MOST else View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    val width = stack.measuredWidth
    val height = minOf(stack.measuredHeight, availableHeight)
    if (width <= 0 || height <= 0) return null
    if (single) {
        // Match a toolbar action without sacrificing its full touch target.
        val pad = ((height - px(KeyboardOverlayStyle.ACTION_HEIGHT_DP.dp)) / 2).coerceIn(0, px(6.dp))
        val face = colors.background(density, width, height - 2 * pad)
        items.single().background = InsetDrawable(colors.ripple(face), 0, pad, 0, pad)
    }
    val x = if (single) anchor.centerX() - width / 2 else anchor.left
    val y = when {
        !single -> anchor.top
        anchor.top - height >= inset -> anchor.top - height
        else -> anchor.bottom
    }
    return FrameLayout(context).apply {
        // Quiet the underlying card outlines without dimming the menu itself.
        if (!single) setBackgroundColor(ColorUtils.setAlphaComponent(colors.palette.background, 138))
        setOnClickListener { dismiss() }
        addView(ScrollView(context).apply {
            if (!single) {
                background = colors.background(density, width, height, sheet = true)
                elevation = inset.toFloat()
                clipToOutline = true
            }
            addView(stack)
        }, FrameLayout.LayoutParams(width, height).apply {
            leftMargin = x.coerceIn(inset, host.width - width - inset)
            topMargin = y.coerceIn(inset, host.height - height - inset)
        })
    }
}

internal fun KeyboardToolViews.menuItem(icon: Int?, label: String, click: () -> Unit) = row().apply {
    val colors = overlay()
    val side = px(12.dp)
    val vertical = px(5.dp)
    minimumHeight = if (icon == null) touch else px(ProductTokens.Size.KeyboardMenuRow)
    gravity = Gravity.CENTER_VERTICAL or if (icon == null) Gravity.CENTER_HORIZONTAL else Gravity.START
    setPaddingRelative(side, vertical, side, vertical)
    if (icon != null) {
        val iconSize = px(ProductTokens.Size.TopBarActionIcon)
        addView(ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(colors.supportingText)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = gap })
    }
    addView(text(label, KeyboardWindows.LABEL_SP).apply {
        typeface = KeyboardTypography.interfaceTypeface(context)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(-2, -2))
    background = RippleDrawable(ColorStateList.valueOf(colors.feedback), null, ColorDrawable(Color.WHITE))
    isFocusable = true
    contentDescription = label
    setOnClickListener { click() }
}
