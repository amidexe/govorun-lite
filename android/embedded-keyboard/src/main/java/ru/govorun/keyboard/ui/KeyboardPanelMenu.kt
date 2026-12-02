package ru.govorun.keyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import com.product.ui.ProductTextStyleItem
import com.product.ui.ProductTokens
import com.product.ui.productTextStyleMenu
import kotlin.math.ceil
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

internal enum class KeyboardPanelMode(val label: Int, val icon: Int) {
    FULL(R.string.keyboard_panel_mode_full, R.drawable.ic_keyboard),
    COMPACT(R.string.keyboard_panel_mode_compact, R.drawable.ic_keyboard),
    FLOATING(R.string.keyboard_panel_mode_floating, R.drawable.ic_emoji_drag),
}

/** One anchored menu shared by the keyboard buttons in all three modes. */
internal class KeyboardPanelMenu(private val context: Context, private val select: (KeyboardPanelMode) -> Unit,
                                 private val onVisibilityChanged: () -> Unit) {
    private var popup: PopupWindow? = null
    val visible get() = popup != null
    private var showingEdit = false
    private data class Colors(val palette: Palette, val start: Int, val end: Int?) {
        val supportingText = palette.muted.takeIf {
            ColorUtils.calculateContrast(it, start) >= 4.5 &&
                (end == null || ColorUtils.calculateContrast(it, end) >= 4.5)
        } ?: palette.text
    }

    private var colors: Colors? = null

    fun setColors(palette: Palette, start: Int, end: Int?) {
        val current = colors
        if (current != null && current.palette == palette && current.start == start && current.end == end) return
        colors = Colors(palette, start, end)
        dismiss()
    }

    fun show(anchor: View, current: KeyboardPanelMode, beside: Boolean): Boolean {
        if (!anchor.isAttachedToWindow || !anchor.isShown) return false
        val colors = colors ?: return false
        val palette = colors.palette
        val metrics = context.resources.displayMetrics
        fun dp(value: Int) = (value * metrics.density).roundToInt()
        val type = KeyboardTypography.interfaceTypeface(context)
        val textMetrics = Paint().apply {
            typeface = type
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, metrics)
        }
        val modes = KeyboardPanelMode.entries
        fun label(mode: KeyboardPanelMode) = context.getText(
            if (mode == KeyboardPanelMode.COMPACT && KeyboardGeometry.landscape(anchor.resources))
                R.string.keyboard_panel_mode_fixed else mode.label,
        )
        val frame = Rect().also(anchor::getWindowVisibleDisplayFrame).apply { inset(dp(8), dp(8)) }
        if (frame.isEmpty) return false
        val textWidth = modes.maxOf { textMetrics.measureText(label(it).toString()) }
        val width = (ceil(textWidth).toInt() + dp(102)).coerceAtMost(frame.width())
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            for (mode in modes) {
                addView(CheckedTextView(context).apply {
                    text = label(mode)
                    isChecked = mode == current
                    typeface = type
                    textSize = 16f
                    setTextColor(palette.text)
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = (ProductTokens.Size.Row.value * metrics.density).roundToInt()
                    setPaddingRelative(dp(16), dp(6), dp(16), dp(6))
                    compoundDrawablePadding = dp(10)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    val symbol = context.getDrawable(mode.icon)?.mutate()?.apply { setTint(colors.supportingText) }
                    val check = if (isChecked) context.getDrawable(R.drawable.ic_done)?.mutate()?.apply {
                        setTint(palette.text)
                    } else null
                    setCompoundDrawablesRelativeWithIntrinsicBounds(symbol, null, check, null)
                    background = RippleDrawable(ColorStateList.valueOf(palette.pressed), null, ColorDrawable(Color.WHITE))
                    isFocusable = true
                    setOnClickListener { dismiss(); select(mode) }
                })
            }
        }
        val content = ScrollView(context).apply { addView(rows) }
        return showPopup(anchor, content, frame, width, colors, beside, edit = false)
    }

    fun showEdit(anchor: View, subtitle: CharSequence, items: List<ProductTextStyleItem>, beside: Boolean,
                 title: CharSequence? = context.getText(R.string.keyboard_improve), edit: Boolean = true): Boolean {
        if (!anchor.isAttachedToWindow || !anchor.isShown) return false
        dismiss()
        val colors = colors ?: return false
        val palette = colors.palette
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val frame = Rect().also(anchor::getWindowVisibleDisplayFrame).apply { inset(dp(8), dp(8)) }
        val maxWidth = minOf((ProductTokens.Size.TextEditMenuWidth.value * density).roundToInt(), frame.width())
        val width = if (title == null && subtitle.isEmpty() && items.isNotEmpty()) {
            val paint = Paint().apply {
                typeface = KeyboardTypography.interfaceTypeface(context)
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, context.resources.displayMetrics)
            }
            (ceil(items.maxOf { paint.measureText(it.label.toString()) }).toInt() + dp(64)).coerceAtMost(maxWidth)
        } else maxWidth
        if (width <= 0 || frame.height() <= 0) return false
        val content = productTextStyleMenu(
            context, title, subtitle, items,
            palette.text, colors.supportingText, palette.pressed, KeyboardTypography.interfaceTypeface(context),
            checkIcon = { context.getDrawable(R.drawable.ic_done) },
        ) { item ->
            dismiss()
            item.action()
        }
        return showPopup(anchor, content, frame, width, colors, beside, edit)
    }

    private fun showPopup(anchor: View, content: View, frame: Rect, width: Int, colors: Colors,
                          beside: Boolean, edit: Boolean): Boolean {
        val density = context.resources.displayMetrics.density
        val gap = (ProductTokens.Spacing.Md.value * density).roundToInt()
        val origin = IntArray(2).also(anchor::getLocationOnScreen)
        val bounds = Rect(origin[0], origin[1], origin[0] + anchor.width, origin[1] + anchor.height)
        fun measure(maxHeight: Int) = content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
        measure(frame.height())
        val left = bounds.left - gap - width
        val right = bounds.right + gap
        val sideX = when {
            !beside -> null
            left >= frame.left && (right + width > frame.right || bounds.centerX() > frame.centerX()) -> left
            right + width <= frame.right -> right
            else -> null
        }
        val above = (bounds.top - gap - frame.top).coerceIn(0, frame.height())
        val below = (frame.bottom - bounds.bottom - gap).coerceIn(0, frame.height())
        val opensAbove = above >= content.measuredHeight || above >= below
        if (sideX == null) {
            val room = if (opensAbove) above else below
            if (room <= 0) return false
            measure(room)
        }
        val height = content.measuredHeight
        val x = sideX ?: bounds.left.coerceIn(frame.left, frame.right - width)
        val y = when {
            sideX != null -> (bounds.centerY() - height / 2).coerceIn(frame.top, frame.bottom - height)
            opensAbove -> minOf(frame.bottom, bounds.top - gap) - height
            else -> maxOf(frame.top, bounds.bottom + gap)
        }
        if (height <= 0) return false
        dismiss()
        val window = PopupWindow(content, width, height, true).apply {
            val radius = ProductTokens.Radius.Lg.value * density
            setBackgroundDrawable(keyboardThemeBackground(colors.start, colors.end, radius))
            elevation = ProductTokens.Spacing.Sm.value * density
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
        }
        window.setOnDismissListener {
            if (popup === window) {
                popup = null
                showingEdit = false
                onVisibilityChanged()
            }
        }
        popup = window
        showingEdit = edit
        window.showAtLocation(anchor, Gravity.TOP or Gravity.LEFT, x, y)
        onVisibilityChanged()
        return true
    }

    fun dismissEdit() {
        if (showingEdit) dismiss()
    }

    fun dismiss() {
        popup?.dismiss()
    }
}
