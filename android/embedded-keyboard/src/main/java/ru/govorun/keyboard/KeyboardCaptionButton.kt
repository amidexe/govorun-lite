// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView

/** Centre the visible lettering on the same line as the icon ink and halo centre. */
class KeyboardCaptionButton(context: Context) : Button(context) {
    private val ink = Rect()

    init { includeFontPadding = false }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!isClickable) info.className = TextView::class.java.name
    }
    override fun onDraw(canvas: Canvas) {
        if (text.isNullOrEmpty()) { super.onDraw(canvas); return }
        paint.getTextBounds(text.toString(), 0, text.length, ink)
        val offset = height / 2f - baseline - (ink.top + ink.bottom) / 2f
        val save = canvas.save(); canvas.translate(0f, offset)
        super.onDraw(canvas); canvas.restoreToCount(save)
    }
}
