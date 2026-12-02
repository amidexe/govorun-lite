package ru.govorun.keyboard.ui

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import com.product.ui.ProductTokens
import java.util.WeakHashMap
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.Palette

// Every refresh used to allocate a new transparent drawable and re-layout the window.
// Window lifetime is owned by Android; this weak set cannot retain a destroyed IME.
private val initializedKeyboardWindows = WeakHashMap<Window, Unit>()

// Decorative space belongs to the IME window, not to the app's content/touch inset.
internal fun keyboardHaloReserve(resources: Resources, compact: Boolean) =
    if (compact) 0 else (40 * resources.displayMetrics.density).toInt()

private class KeyboardWindowBackground(private val root: View, color: Int) : ColorDrawable(color) {
    private var end: Int? = null
    private var gradient: GradientDrawable? = null

    fun update(start: Int, end: Int?) {
        if (color == start && this.end == end) return
        color = start
        this.end = end
        gradient = end?.let { keyboardThemeBackground(start, it, 0f) }
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        val top = bounds.top + root.paddingTop
        canvas.clipRect(bounds.left, top, bounds.right, bounds.bottom)
        val shade = gradient
        if (shade == null) super.draw(canvas) else {
            shade.setBounds(bounds.left, top, bounds.right, bounds.bottom)
            shade.draw(canvas)
        }
        canvas.restoreToCount(saved)
    }
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal fun keyboardWindowBackground(root: View, palette: Palette, compact: Boolean = false, floating: Boolean = false) {
    val color = palette.background
    val fill = when {
        floating || (compact && canHideImeStrip) -> Color.TRANSPARENT
        compact -> ColorUtils.compositeColors(
            keyboardToolbarTint(palette, Appearance.prefs(root.context).getBoolean("borders", true)), color,
        )
        else -> color
    }
    val end = if (compact || floating) null else keyboardTheme(root.context)?.gradientEnd(color)
    val background = root.background as? KeyboardWindowBackground
        ?: KeyboardWindowBackground(root, fill).also { root.background = it }
    background.update(fill, end)
}

private fun compactDockMargin(root: View): Int =
    if (canHideImeStrip) {
        ((if (KeyboardGeometry.landscape(root.resources)) 10 else 8) * root.resources.displayMetrics.density).roundToInt()
    } else 0

private fun compactDockBottom(root: View, insets: WindowInsets): Int {
    val cutout = insets.getInsets(WindowInsets.Type.displayCutout()).bottom
    if (!canHideImeStrip) {
        return maxOf(insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.captionBar()).bottom, cutout)
    }
    // Window metrics exclude the outgoing local IME caption from the system navigation area.
    val systemButtons = (root.context as? InputMethodService)?.window?.window
        ?.windowManager?.currentWindowMetrics?.windowInsets?.getInsets(WindowInsets.Type.tappableElement())?.bottom ?: 0
    return maxOf(systemButtons, cutout, (26 * root.resources.displayMetrics.density).roundToInt())
}

internal fun dockedCompactBounds(root: View): Rect {
    val density = root.resources.displayMetrics.density
    val margin = compactDockMargin(root)
    val bottom = root.height - (root.rootWindowInsets?.let { compactDockBottom(root, it) } ?: root.paddingBottom)
    val height = ((if (canHideImeStrip) DOCKED_COMPACT_HEIGHT_DP.toFloat() else ProductTokens.Size.Row.value) * density).roundToInt()
    return Rect(root.paddingLeft + margin, bottom - height, root.width - root.paddingRight - margin, bottom)
}

/** Keep the painted window edge-to-edge; safe areas constrain controls, not its background. */
internal fun applyKeyboardWindowLayout(root: View, surface: View?, header: View?, compact: Boolean, insets: WindowInsets): Int {
    val floating = (header as? KeyboardHeader)?.floating == true
    val capsule = compact && canHideImeStrip
    val window = (root.context as? InputMethodService)?.window?.window
    window?.let { compactSystemStrip(it, compact) }
    val nav = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.captionBar())
    val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
    val left = maxOf(nav.left, cutout.left); val right = maxOf(nav.right, cutout.right)
    val width = root.width.takeIf { it > 0 } ?: root.resources.displayMetrics.widthPixels
    val landscape = KeyboardGeometry.landscape(root.resources)
    val density = root.resources.displayMetrics.density
    val unit = KeyboardGeometry.unit(width, root.resources)
    val bottom = if (floating) maxOf(nav.bottom, cutout.bottom)
    else if (compact) compactDockBottom(root, insets)
    else maxOf(nav.bottom, KeyboardGeometry.dockedBottomReserve(unit, root.resources))
    val top = if (floating) maxOf(insets.getInsets(WindowInsets.Type.statusBars()).top, cutout.top)
    else if (capsule) (24 * density).toInt() else keyboardHaloReserve(root.resources, compact)
    root.setPadding(left, top, right, bottom)
    val side = if (landscape && !compact) maxOf((width * .05f).toInt(), left, right) else 0
    fun margin(view: View?, start: Int, end: Int) {
        val params = view?.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (params.leftMargin == start && params.rightMargin == end) return
        params.leftMargin = start; params.rightMargin = end; view.layoutParams = params
    }
    margin(surface, if (side > 0) side - left else 0, if (side > 0) side - right else 0)
    val dockEdge = compactDockMargin(root)
    if (floating) margin(header, 0, 0)
    else if (capsule) margin(header, dockEdge, dockEdge)
    else margin(header, if (side > 0) side - left else 0, if (side > 0) side - right else 0)
    return nav.bottom
}

internal fun keyboardWindowInsets(root: View, out: InputMethodService.Insets, compact: Boolean = false) {
    val location = IntArray(2); root.getLocationInWindow(location)
    val top = location[1] + root.paddingTop
    out.contentTopInsets = top
    out.visibleTopInsets = top
    out.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
    if (compact) {
        val header = (root as? ViewGroup)?.getChildAt(0) as? KeyboardHeader
        if (header != null) {
            if (header.floating) {
                val windowBottom = (root.context as InputMethodService).window.window?.decorView?.height
                    ?.takeIf { it > 0 } ?: location[1] + root.height
                out.contentTopInsets = windowBottom
                out.visibleTopInsets = windowBottom
            }
            header.getLocationInWindow(location)
            out.touchableRegion.set(location[0], location[1], location[0] + header.width, location[1] + header.height)
        } else out.touchableRegion.setEmpty()
        return
    }
    out.touchableRegion.set(location[0], top, location[0] + root.width, location[1] + root.height)
}

/** The opaque input view supplies the navigation background on edge-to-edge Android. */
@Suppress("DEPRECATION")
internal fun configureKeyboardWindow(window: Window, background: Int, floating: Boolean = false) {
    val samsungNavigation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
        Build.MANUFACTURER.equals("samsung", ignoreCase = true)
    if (initializedKeyboardWindows.put(window, Unit) == null) {
        window.setBackgroundDrawableResource(android.R.color.transparent)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            window.attributes = attrs
        }
        if (samsungNavigation) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        }
    }
    val height = if (floating) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
    if (window.attributes.height != height) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
    val bottom = keyboardTheme(window.context)?.gradientEnd(background) ?: background
    window.isNavigationBarContrastEnforced = false
    // On One UI, the default bar can be opaque even when the IME has already drawn behind it.
    if (samsungNavigation) window.navigationBarColor = Color.TRANSPARENT
    else if (Build.VERSION.SDK_INT < 35) window.navigationBarColor = if (floating) Color.TRANSPARENT else bottom
    window.insetsController?.setSystemBarsAppearance(
        if (Color.luminance(bottom) > 0.5f) APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
        APPEARANCE_LIGHT_NAVIGATION_BARS,
    )
}
