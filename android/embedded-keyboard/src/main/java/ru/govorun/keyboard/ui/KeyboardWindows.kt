package ru.govorun.keyboard.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.TextView
import com.product.ui.ProductNotice
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.KeyboardService
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import com.product.ui.ProductTextStyleItem
import com.product.ui.ProductTokens
import com.product.ui.productTextStyleMenu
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

/** Bound to the current IME view, never to the process or an activity. */
internal class KeyboardWindows(
    private val header: KeyboardHeader,
    private val select: (KeyboardPanelMode) -> Unit,
    private val onVisibilityChanged: () -> Unit,
) : ProductNotice.PopupStyle {
    private val context get() = header.context
    private val notice = ProductNotice(header, popupStyle = this)
    private var toolNotice: ProductNotice? = null

    private fun noticeStyle(): ProductNotice.Style {
        val style = overlay()
        return ProductNotice.Style(style.fill, style.text, KeyboardTypography.interfaceTypeface(context))
    }

    fun updateNotice(message: String?, action: (() -> Unit)?) {
        notice.update(message, action, ::noticeStyle)
    }

    fun noticeTimeout(actionable: Boolean) = notice.timeoutMillis(actionable)

    fun showToolNotice(anchor: View, message: String) {
        clearToolNotice()
        toolNotice = ProductNotice(anchor, popupStyle = this).also { it.show(message, noticeStyle()) }
    }

    fun clearToolNotice() {
        toolNotice?.reset()
        toolNotice = null
    }

    fun reset() {
        notice.reset()
        clearToolNotice()
        dismiss()
    }

    override fun prepare(label: TextView, actionable: Boolean) {
        val density = label.resources.displayMetrics.density
        val side = (16 * density).roundToInt()
        label.setPadding(side, label.paddingTop, side, label.paddingBottom)
        label.textSize = LABEL_SP
        if (actionable) label.minHeight = (ProductTokens.Size.TouchTarget.value * density).roundToInt()
    }

    override fun popup(label: View, surface: Int) =
        window(label, label.measuredWidth, label.measuredHeight, overlay()).apply {
            isTouchable = label.isClickable
        }

    companion object {
        const val LABEL_SP = KeyboardTypography.PANEL_LABEL_SP
        private const val TITLE_SP = 16f

        // Keep list ripples and scrolling rows inside the popup's rounded outline.
        private val menuOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radius = KeyboardOverlayStyle.radius(view.resources.displayMetrics.density, view.width, view.height, sheet = true)
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }

        // A gesture must keep its original pointer stream. Only menus take focus.
        private fun window(content: View, width: Int, height: Int, style: KeyboardOverlayStyle,
                           menu: Boolean = false) = PopupWindow(content, width, height, menu).apply {
            setBackgroundDrawable(style.background(content.resources.displayMetrics.density, width, height, sheet = menu))
            if (menu) {
                content.outlineProvider = menuOutline
                content.clipToOutline = true
            }
            elevation = ProductTokens.Spacing.Sm.value * content.resources.displayMetrics.density
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
            isOutsideTouchable = menu
        }

        fun gesture(content: View, width: Int, height: Int, style: KeyboardOverlayStyle, touchable: Boolean) =
            window(content, width, height, style).apply {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
                isOutsideTouchable = touchable
                isTouchable = touchable
            }
    }

    private var popup: PopupWindow? = null
    val visible get() = popup != null
    private var showingEdit = false
    var colors: KeyboardOverlayStyle? = null
        private set

    private fun overlay() = colors ?: KeyboardOverlayStyle.resolve(context)

    fun setColors(palette: Palette, tint: Int, gradientEnd: Int?): KeyboardOverlayStyle {
        val current = colors
        if (current != null && current.palette == palette && current.tint == tint &&
            current.gradientEnd == gradientEnd) return current
        val style = KeyboardOverlayStyle(palette, tint, gradientEnd)
        colors = style
        if (current != null) {
            reset()
            header.requestLayout()
        }
        return style
    }

    fun show(anchor: View, current: KeyboardPanelMode, beside: Boolean): Boolean {
        if (!anchor.isAttachedToWindow || !anchor.isShown) return false
        val colors = colors ?: return false
        val palette = colors.palette
        val metrics = context.resources.displayMetrics
        fun dp(value: Int) = (value * metrics.density).roundToInt()
        val type = KeyboardTypography.interfaceTypeface(context)
        val modes = KeyboardPanelMode.entries
        fun label(mode: KeyboardPanelMode) = context.getText(
            if (mode == KeyboardPanelMode.COMPACT && KeyboardGeometry.landscape(anchor.resources))
                R.string.keyboard_panel_mode_fixed else mode.label,
        )
        val frame = Rect().also(anchor::getWindowVisibleDisplayFrame).apply { inset(dp(8), dp(8)) }
        if (frame.isEmpty) return false
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            for (mode in modes) {
                addView(CheckedTextView(context).apply {
                    text = label(mode)
                    isChecked = mode == current
                    typeface = type
                    textSize = LABEL_SP
                    setTextColor(palette.text)
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = (ProductTokens.Size.KeyboardMenuRow.value * metrics.density).roundToInt()
                    setPaddingRelative(dp(12), dp(5), dp(12), dp(5))
                    compoundDrawablePadding = dp(10)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    val symbol = context.getDrawable(mode.icon)?.mutate()?.apply { setTint(colors.supportingText) }
                    val check = if (isChecked) context.getDrawable(R.drawable.ic_done)?.mutate()?.apply {
                        setTint(palette.text)
                    } else null
                    setCompoundDrawablesRelativeWithIntrinsicBounds(symbol, null, check, null)
                    background = RippleDrawable(ColorStateList.valueOf(colors.feedback), null, ColorDrawable(Color.WHITE))
                    isFocusable = true
                    setOnClickListener { dismiss(); select(mode) }
                })
            }
        }
        val content = ScrollView(context).apply { addView(rows) }
        return showPopup(anchor, content, frame, frame.width(), colors, beside, edit = false)
    }

    fun showEdit(anchor: View, subtitle: CharSequence, items: List<ProductTextStyleItem>, beside: Boolean,
                 title: CharSequence? = context.getText(R.string.keyboard_improve), edit: Boolean = true,
                 onSubtitleClick: (() -> Unit)? = null, onCancel: (() -> Unit)? = null): Boolean {
        if (!anchor.isAttachedToWindow || !anchor.isShown) return false
        dismiss()
        val colors = colors ?: return false
        val palette = colors.palette
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val frame = Rect().also(anchor::getWindowVisibleDisplayFrame).apply { inset(dp(8), dp(8)) }
        val maxWidth = minOf((ProductTokens.Size.TextEditMenuWidth.value * density).roundToInt(), frame.width())
        if (maxWidth <= 0 || frame.height() <= 0) return false
        var selected = false
        val content = productTextStyleMenu(
            context, title, subtitle, items,
            palette.text, colors.supportingText, colors.feedback, KeyboardTypography.interfaceTypeface(context),
            itemSizeSp = LABEL_SP, titleSizeSp = TITLE_SP, maxLabelLines = 2, compact = true,
            checkIcon = { context.getDrawable(R.drawable.ic_done) },
            onSubtitleClick = onSubtitleClick?.let { action -> { dismiss(); action() } },
        ) { item ->
            selected = true
            dismiss()
            item.action()
        }
        return showPopup(anchor, content, frame, maxWidth, colors, beside, edit) {
            if (!selected) onCancel?.invoke()
        }
    }

    private fun showPopup(anchor: View, content: View, frame: Rect, maxWidth: Int, colors: KeyboardOverlayStyle,
                          beside: Boolean, edit: Boolean, onDismiss: (() -> Unit)? = null): Boolean {
        val density = context.resources.displayMetrics.density
        val inset = (ProductTokens.Spacing.Sm.value * density).roundToInt()
        content.setPadding(inset, inset, inset, inset)
        val gap = (ProductTokens.Spacing.Md.value * density).roundToInt()
        val origin = IntArray(2).also(anchor::getLocationOnScreen)
        val bounds = Rect(origin[0], origin[1], origin[0] + anchor.width, origin[1] + anchor.height)
        // Measure the rendered rows, including captions, checks and scaled fonts.
        content.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(frame.height(), View.MeasureSpec.AT_MOST),
        )
        val width = content.measuredWidth
        if (width <= 0) return false
        fun measure(maxHeight: Int) = content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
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
        val window = window(content, width, height, colors, menu = true)
        window.setOnDismissListener {
            onDismiss?.invoke()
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

internal fun KeyboardService.showKeyboardNotice(label: Int) {
    if (!headerInitialized) return
    val message = getString(label)
    val pane = toolPane
    when {
        pane?.isShown == true -> header.windows.showToolNotice(pane, message)
        header.isShown -> header.showNotice(message)
    }
}
