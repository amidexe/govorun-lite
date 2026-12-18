// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.compose.ui.unit.dp
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.KeyboardClipboardPanel.Card

internal class KeyboardClipboardCard(
    private val ui: KeyboardToolViews,
    onTap: (Card) -> Unit,
    onHold: (Card) -> Boolean,
    onMore: (View, Card) -> Unit,
) : LinearLayout(ui.context) {
    private val message = ui.text("").apply {
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
    }
    private val alias = ui.text("", 13f).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, ui.px(ProductTokens.Spacing.Xs), 0, ui.px(ProductTokens.Spacing.Sm))
    }
    private val marker = ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val more = ui.icon(R.drawable.ic_clipboard_more, R.string.keyboard_clipboard_item_actions) {}
    private var entry: Card? = null
    private var choosing = false
    private var lastColors: Pair<Int, Int>? = null

    init {
        orientation = VERTICAL
        minimumHeight = ui.touch
        gravity = Gravity.CENTER_VERTICAL
        // Let short text share the menu's 48 dp touch target instead of padding the whole row.
        setPaddingRelative(ui.gap, 0, ui.gap, 0)
        message.setPadding(0, ui.gap, 0, ui.gap)
        val row = ui.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(message, LayoutParams(0, -2, 1f))
            val actionWidth = ui.px(32.dp)
            addView(more, LayoutParams(actionWidth, ui.touch))
            val actionRow = this
            more.setOnClickListener { anchor -> entry?.let { onMore(anchor, it) } }
            more.addOnLayoutChangeListener { button, _, _, _, _, _, _, _, _ ->
                val area = Rect().also(button::getHitRect)
                if (actionRow.layoutDirection == LAYOUT_DIRECTION_RTL) area.right = area.left + ui.touch
                else area.left = area.right - ui.touch
                actionRow.touchDelegate = object : TouchDelegate(area, button) {
                    override fun onTouchEvent(event: MotionEvent) = button.visibility == VISIBLE && super.onTouchEvent(event)
                }
            }
            more.setPaddingRelative(ui.px(6.dp), 0, ui.px(6.dp), 0)
            more.scaleType = ImageView.ScaleType.FIT_CENTER
            val icon = ui.px(ProductTokens.Size.TopBarNavigationIcon)
            marker.setPadding((actionWidth - icon) / 2, 0, (actionWidth - icon) / 2, 0)
            addView(marker, LayoutParams(actionWidth, ui.touch))
        }
        addView(row, LayoutParams(-1, -2))
        addView(alias, LayoutParams(-1, -2))
        isFocusable = true
        setOnClickListener { entry?.let(onTap) }
        setOnLongClickListener { entry?.let(onHold) ?: false }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (isLongClickable && !choosing) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                    AccessibilityNodeInfo.ACTION_LONG_CLICK,
                    context.getString(R.string.keyboard_clipboard_expand),
                ))
            }
        }
    }

    fun bind(card: Card, size: Float, palette: Palette, choosing: Boolean, checked: Boolean,
             editable: Boolean, wide: Boolean) {
        this.entry = card
        this.choosing = choosing
        // Trim only the preview. Insertion and editing use the original card text.
        val preview = card.text.trimStart()
        if (message.text != preview) message.text = preview
        if (message.textSize != ui.textPx(size)) {
            message.textSize = size
            message.lineHeight = ui.textPx(size * 1.4f).roundToInt()
        }
        message.setTextColor(palette.text)

        val shortcut = card.template?.alias.orEmpty()
        message.maxLines = if (wide) 2 else 3
        if (alias.text != shortcut) alias.text = shortcut
        alias.visibility = if (shortcut.isEmpty()) GONE else VISIBLE
        alias.setTextColor(palette.muted)

        more.visibility = if (choosing || !editable) GONE else VISIBLE
        isLongClickable = editable
        more.setColorFilter(palette.muted)
        marker.visibility = if (choosing) VISIBLE else GONE
        if (choosing) {
            marker.setImageResource(if (checked) R.drawable.ic_clipboard_selected else R.drawable.ic_clipboard_select)
            marker.setColorFilter(if (checked) palette.text else palette.muted)
        }
        isSelected = checked
        stateDescription = when {
            checked -> context.getString(R.string.keyboard_clipboard_selected)
            card.isCurrent -> context.getString(R.string.keyboard_clipboard_current)
            else -> null
        }
        // Saved content belongs to the keyboard palette. Only the menu uses the overlay surface.
        val fill = when {
            checked -> palette.special
            choosing -> Appearance.mix(palette.background, palette.key, .6f)
            else -> palette.key
        }
        val colors = fill to palette.pressed
        if (colors != lastColors) {
            val radius = ui.px(ProductTokens.Radius.Md).toFloat()
            background = RippleDrawable(ColorStateList.valueOf(palette.pressed),
                Appearance.background(fill, radius), Appearance.background(Color.WHITE, radius))
            lastColors = colors
        }
    }
}
