// SPDX-License-Identifier: MIT
package com.product.ui

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt

/** A short Govorun message near its source, without changing the host window's layout. */
class ProductNotice(
    private val anchor: View,
    private val overlayManager: WindowManager? = null,
    private val popupStyle: PopupStyle? = null,
) {
    interface PopupStyle {
        fun prepare(label: TextView, actionable: Boolean)
        fun popup(label: View, surface: Int): PopupWindow
    }

    data class Style(val surface: Int, val text: Int, val typeface: Typeface)

    private val context get() = anchor.context
    private val density get() = anchor.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var removeWindow: (() -> Unit)? = null
    private var current: String? = null
    private var currentAction: (() -> Unit)? = null
    private var generation = 0
    private val dismiss = Runnable { hide() }

    fun timeoutMillis(actionable: Boolean = false): Long {
        val flags = AccessibilityManager.FLAG_CONTENT_TEXT or
            (if (actionable) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0)
        return context.getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(4_000, flags).toLong()
    }

    fun show(message: String, style: Style) {
        current = null
        update(message) { style }
    }

    fun update(message: String?, onClick: (() -> Unit)? = null, resolveStyle: () -> Style) {
        val action = onClick.takeIf { overlayManager == null }
        if (message == current && action === currentAction) return
        reset()
        current = message
        currentAction = action
        if (message == null) return
        val pending = generation
        anchor.post {
            if (pending != generation || !anchor.isAttachedToWindow || !anchor.isShown) return@post
            val margin = dp(8f)
            val visible = visibleBounds().apply { inset(margin, margin) }
            val origin = IntArray(2).also(anchor::getLocationOnScreen)
            val maxWidth = minOf(visible.width(), dp(320f))
            if (maxWidth <= 0) return@post
            val style = resolveStyle()
            val label = TextView(context).apply {
                text = message
                textSize = 14f
                typeface = style.typeface
                val surface = style.surface or Color.BLACK
                val ink = style.text or Color.BLACK
                val surfaceLuminance = Color.luminance(surface) + .05f
                val inkLuminance = Color.luminance(ink) + .05f
                val contrast = maxOf(surfaceLuminance, inkLuminance) / minOf(surfaceLuminance, inkLuminance)
                setTextColor(if (contrast >= 4.5f) ink else if (surfaceLuminance >= .225f) Color.BLACK else Color.WHITE)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minHeight = dp(40f)
                gravity = Gravity.CENTER
                setPadding(dp(20f), dp(8f), dp(20f), dp(8f))
                popupStyle?.prepare(this, action != null)
                measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                if (popupStyle == null) background = GradientDrawable().apply {
                    cornerRadius = measuredHeight / 2f
                    setColor(surface)
                }
                if (action != null) {
                    isFocusable = true
                    setOnClickListener {
                        reset()
                        action()
                    }
                }
            }
            val above = origin[1] - margin - label.measuredHeight
            val below = origin[1] + anchor.height + margin
            val y = when {
                above >= visible.top -> above
                below + label.measuredHeight <= visible.bottom -> below
                else -> return@post
            }
            val x = (origin[0] + (anchor.width - label.measuredWidth) / 2)
                .coerceIn(visible.left, visible.right - label.measuredWidth)
            removeWindow = try {
                val manager = overlayManager
                if (manager == null) showPopup(label, x, y, style.surface) else showOverlay(manager, label, x, y)
            } catch (_: WindowManager.BadTokenException) {
                return@post
            }
            anchor.announceForAccessibility(message)
            handler.postDelayed(dismiss, timeoutMillis(actionable = action != null))
        }
    }

    private fun visibleBounds(): Rect {
        val metrics = overlayManager?.currentWindowMetrics ?: return Rect().also(anchor::getWindowVisibleDisplayFrame)
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        return Rect(metrics.bounds).apply {
            set(left + bars.left, top + bars.top, right - bars.right, bottom - bars.bottom)
        }
    }

    private fun showPopup(label: View, x: Int, y: Int, surface: Int): () -> Unit {
        val window = popupStyle?.popup(label, surface) ?: PopupWindow(label, label.measuredWidth, label.measuredHeight, false).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isTouchable = label.isClickable
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
        }
        window.showAtLocation(anchor, Gravity.TOP or Gravity.LEFT, x, y)
        return window::dismiss
    }

    private fun showOverlay(manager: WindowManager, label: View, x: Int, y: Int): () -> Unit {
        val params = WindowManager.LayoutParams(
            label.measuredWidth, label.measuredHeight, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "Govorun notice"
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = x
            this.y = y
            setFitInsetsTypes(0)
        }
        manager.addView(label, params)
        return {
            try { manager.removeViewImmediate(label) } catch (_: IllegalArgumentException) { }
        }
    }

    fun reset() {
        generation++
        hide()
        current = null
        currentAction = null
    }

    private fun hide() {
        handler.removeCallbacks(dismiss)
        removeWindow?.invoke()
        removeWindow = null
    }

    private fun dp(value: Float) = (value * density).roundToInt()
}
