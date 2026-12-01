// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.unit.Dp
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.EmbeddedVoiceProvider
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.KeyboardTypography

internal class KeyboardToolViews(val context: Context) {
    private val density = context.resources.displayMetrics.density
    private val host = context.applicationContext as EmbeddedVoiceProvider
    val typeface get() = host.keyboardStatusTypeface(context) ?: KeyboardTypography.typeface(context)
    val palette get() = Appearance.palette(context)
    val touch get() = px(ProductTokens.Size.TouchTarget)
    val inset get() = px(ProductTokens.Spacing.Section)
    val gap get() = px(ProductTokens.Spacing.Lg)

    fun px(size: Dp) = (size.value * density).roundToInt()
    fun textPx(size: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, context.resources.displayMetrics)

    fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun text(label: CharSequence, size: Float = 14f) = TextView(context).apply {
        text = label
        textSize = size
        typeface = this@KeyboardToolViews.typeface
        setTextColor(palette.text)
    }

    fun title(label: CharSequence) = text(label, 15f).apply {
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setAccessibilityHeading(true)
    }

    fun icon(drawable: Int, description: Int, size: Dp = ProductTokens.Size.TopBarActionIcon, click: () -> Unit) =
        KeyboardIcons.button(context, drawable, context.getString(description), click).apply {
            val padding = (touch - px(size)) / 2
            setPadding(padding, padding, padding, padding)
            background = null
            KeyboardIcons.tintHeaderButton(this, palette.muted)
        }

    fun addIcon(row: LinearLayout, view: View) = row.addView(view, LinearLayout.LayoutParams(touch, touch))

    fun addFlexible(row: LinearLayout, view: View, height: Int = touch) =
        row.addView(view, LinearLayout.LayoutParams(0, height, 1f))

    fun ripple(color: Int, radius: Dp) = RippleDrawable(ColorStateList.valueOf(palette.pressed),
        Appearance.background(color, px(radius).toFloat()), Appearance.background(Color.WHITE, px(radius).toFloat()))
}
