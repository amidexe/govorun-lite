package ru.govorun.keyboard.ui

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsets
import java.util.WeakHashMap
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.Palette

internal const val DOCKED_COMPACT_HEIGHT_DP = 56
internal val canHideImeStrip get() = Build.VERSION.SDK_INT >= 36

private val hiddenImeStrips = WeakHashMap<Window, Boolean>()
internal fun compactSystemStrip(window: Window, hide: Boolean) {
    if (!canHideImeStrip) return
    val visible = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.captionBar())
    if ((hide && visible == false) || (!hide && hiddenImeStrips[window] != true)) return
    hiddenImeStrips[window] = hide
    if (hide) window.insetsController?.hide(WindowInsets.Type.captionBar())
    else window.insetsController?.show(WindowInsets.Type.captionBar())
}

/** The dock shares its controls with the ordinary header and paints a single capsule. */
internal class KeyboardCompactPanel(
    private val header: KeyboardHeader,
) {
    private val context get() = header.context
    private val density get() = header.resources.displayMetrics.density
    private var colors: Pair<Palette, Int?>? = null
    var active = false
        private set
    private val plate = View(context).apply {
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun attach() {
        header.addView(plate, 0)
    }
    fun mode(compact: Boolean): Boolean {
        if (compact == active) return false
        active = compact
        colors = null
        return true
    }
    fun updateVisibility() {
        plate.visibility = if (active && !header.floating) View.VISIBLE else View.GONE
        if (active && !header.floating) header.elevation = 0f
    }
    fun measure(width: Int, rowHeight: Int) {
        if (!active) return
        plate.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(rowHeight, View.MeasureSpec.EXACTLY))
    }
    fun layout(rowTop: Int) {
        if (active) plate.layout(0, rowTop, plate.measuredWidth, rowTop + plate.measuredHeight)
    }
    fun decorate(p: Palette, gradientEnd: Int?) {
        if (!active) return
        header.setBackgroundColor(Color.TRANSPARENT)
        val style = p to gradientEnd
        if (colors == style) return
        colors = style
        plate.background = keyboardThemeBackground(p.accent, gradientEnd,
            if (canHideImeStrip) DOCKED_COMPACT_HEIGHT_DP * density / 2 else 0f)
    }

}
