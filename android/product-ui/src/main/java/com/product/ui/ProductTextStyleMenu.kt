package com.product.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

data class ProductTextStyleItem(
    val label: CharSequence,
    val action: () -> Unit,
    val detail: CharSequence? = null,
    val separatorBefore: Boolean = false,
    val checked: Boolean = false,
)

fun productTextStyleMenu(
    context: Context,
    title: CharSequence?,
    subtitle: CharSequence,
    items: List<ProductTextStyleItem>,
    ink: Int,
    supportingInk: Int,
    pressed: Int,
    font: Typeface = context.resources.getFont(R.font.geist_variable),
    checkIcon: () -> Drawable? = { null },
    onItemClick: (ProductTextStyleItem) -> Unit = { it.action() },
): ScrollView {
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).roundToInt()
    fun textBlock(label: CharSequence, size: Float, color: Int) = TextView(context).apply {
        typeface = font
        textSize = size
        setTextColor(color)
        text = label
    }
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, dp(4))
        if (title != null || subtitle.isNotEmpty()) addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            title?.let { addView(textBlock(it, 18f, ink).apply { isAccessibilityHeading = true }) }
            if (subtitle.isNotEmpty()) addView(textBlock(subtitle, 13f, supportingInk))
        })
        items.forEach { item ->
            if (item.separatorBefore) addView(View(context).apply {
                setBackgroundColor(Color.argb(48, Color.red(supportingInk), Color.green(supportingInk), Color.blue(supportingInk)))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (ProductTokens.Size.Row.value * density).roundToInt()
                setPadding(dp(16), dp(5), dp(16), dp(5))
                background = RippleDrawable(ColorStateList.valueOf(pressed), null, ColorDrawable(Color.WHITE))
                addView(textBlock(item.label, 16f, ink).apply {
                    if (item.checked) {
                        val check = checkIcon()?.mutate()?.apply { setTint(ink) }
                        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, check, null)
                    }
                })
                item.detail?.let { addView(textBlock(it, 13f, supportingInk)) }
                isFocusable = true
                setOnClickListener { onItemClick(item) }
            })
        }
    }
    return ScrollView(context).apply { addView(content) }
}
