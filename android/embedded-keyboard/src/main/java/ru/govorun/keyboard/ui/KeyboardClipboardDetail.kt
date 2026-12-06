// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.product.ui.ProductTokens
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.R

internal class KeyboardClipboardDetail(
    private val ui: KeyboardToolViews,
    text: String,
    fontSize: Float,
    collapse: () -> Unit,
) : LinearLayout(ui.context) {
    private val actions = ui.row()

    init {
        orientation = VERTICAL
        isClickable = true
        setBackgroundColor(ui.palette.background)
        val inset = ui.px(ProductTokens.Spacing.Md)
        setPaddingRelative(inset, inset, inset, 0)
        val sheet = FrameLayout(context).apply {
            background = Appearance.background(ui.palette.key, ui.px(ProductTokens.Radius.Md).toFloat())
            clipToOutline = true
        }
        sheet.addView(ScrollView(context).apply {
            isFillViewport = true
            addView(ui.text(text, fontSize).apply {
                setPaddingRelative(ui.gap, ui.gap, ui.gap, ui.gap)
                setTextColor(ui.palette.text)
                breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            })
        }, FrameLayout.LayoutParams(-1, -1).apply { marginEnd = ui.touch })
        sheet.addView(ui.icon(R.drawable.ic_clipboard_collapse, R.string.keyboard_clipboard_collapse, click = collapse),
            FrameLayout.LayoutParams(ui.touch, ui.touch, Gravity.TOP or Gravity.END))
        addView(sheet, LayoutParams(-1, 0, 1f))
        addView(actions, LayoutParams(-1, ui.touch))
    }

    fun addAction(icon: Int, title: Int, showLabel: Boolean, click: () -> Unit) {
        if (showLabel) ui.addFlexible(actions, ui.clipboardAction(icon, title, false, click))
        else ui.addIcon(actions, ui.icon(icon, title, click = click))
    }
}
