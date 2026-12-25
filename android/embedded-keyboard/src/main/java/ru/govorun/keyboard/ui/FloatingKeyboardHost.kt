// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import com.product.ui.ProductTokens
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.editor.resize
import kotlin.math.abs
import kotlin.math.roundToInt

internal val KeyboardService.floatingKeys: FloatingKeyboardHost?
    get() = if (rootInitialized) root.parent as? FloatingKeyboardHost else null

/** The real IME moves as a single view. No overlay permission, second keyboard,
 * coordinate translation in the decoder, or second set of suggestion models. */
internal class FloatingKeyboardHost(private val ime: KeyboardService) : FrameLayout(ime) {
    private val panel = ime.root
    private val keys = ime.surface
    private val prefs = Appearance.prefs(ime)
    private val location = IntArray(2)
    private val slop = ViewConfiguration.get(ime).scaledTouchSlop
    private val d get() = resources.displayMetrics.density
    private val portraitKey = "keyboard_float_portrait"
    private val landscapeKey = "keyboard_float_landscape"
    private var floatPositionKey = ""
    private var enabled = false
    var active = false
        private set
    private var placement = FloatingPlacement()
    private var geometry: FloatingKeyGeometry? = null
    private var box = FloatingBox(0, 0, 0, 0)
    private var colors: Palette? = null
    private var editing = false
    private var snap = false
    private val endEdit = Runnable { if (drag == null) edit(false) }
    private var controls: FloatingKeyControls? = null
    private val shape = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, ProductTokens.Radius.Lg.value * d)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        addView(panel, LayoutParams(-1, -2))
    }

    private fun load() {
        val next = if (KeyboardGeometry.landscape(resources)) landscapeKey else portraitKey
        if (floatPositionKey == next) return
        floatPositionKey = next
        enabled = prefs.getBoolean(floatPositionKey, false)
        placement = FloatingPlacement(prefs.getFloat(floatPositionKey + "_x", .9f), prefs.getFloat(floatPositionKey + "_y", .8f),
            prefs.getFloat(floatPositionKey + "_width", 0f), prefs.getFloat(floatPositionKey + "_pitch", 0f))
        cancelDrag()
        edit(false)
        requestLayout()
    }

    private fun remember(position: FloatingPlacement) {
        placement = position
        prefs.edit().putFloat(floatPositionKey + "_x", position.x).putFloat(floatPositionKey + "_y", position.y)
            .putFloat(floatPositionKey + "_width", position.width).putFloat(floatPositionKey + "_pitch", position.pitch).apply()
    }

    fun toggle() {
        load()
        enabled = !enabled
        prefs.edit().putBoolean(floatPositionKey, enabled).apply()
        ime.resize()
        if (active) edit(true)
    }

    fun sync(palette: Palette) {
        load()
        val show = enabled && !keys.compact
        if (show != active) {
            active = show
            cancelDrag()
            edit(false)
            keys.floatingKeys = show
            keys.supportsSplit = !show
            if (show && controls == null) {
                val row = FloatingKeyControls(context, ::toggle, ::reset, { edit(!editing) }, ::changeSize)
                controls = row
                addView(row, LayoutParams(-1, -2))
            }
            controls?.visibility = if (show) VISIBLE else GONE
            controls?.editing(false)
            panel.outlineProvider = if (show) shape else ViewOutlineProvider.BACKGROUND
            panel.clipToOutline = show
            panel.elevation = if (show) 6 * d else 0f
            controls?.elevation = panel.elevation
            if (!show) {
                keys.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                panel.setPadding(0, 0, 0, 0)
            }
            keys.requestLayout()
            panel.requestApplyInsets()
            requestLayout()
        }
        if (active && colors != palette) {
            colors = palette
            controls?.colors(palette)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!active) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val bars = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or
            WindowInsets.Type.displayCutout() or WindowInsets.Type.mandatorySystemGestures())
        val margin = (10 * d).roundToInt()
        val left = (bars?.left ?: 0) + margin
        val top = (bars?.top ?: 0) + margin
        val available = FloatingBox(left, top, (w - left - (bars?.right ?: 0) - margin).coerceAtLeast(1),
            (h - top - (bars?.bottom ?: 0) - margin).coerceAtLeast(1))
        val strip = ime.header.rowHeight
        val rows = if (keys.numberRow || keys.visibleSymbolRow != null) 5 else 4
        val current = FloatingKeyGeometry(available, d, strip, rows)
        if (current != geometry) {
            cancelDrag()
            geometry = current
        }
        if (drag == null) box = current.restore(placement)
        val edge = (4 * d).roundToInt()
        panel.setPadding(edge, 0, edge, current.handle)
        val header = if (ime.header.visibility == GONE) 0 else strip
        keys.layoutParams.height = (box.height - current.handle - header).coerceAtLeast(1)
        val width = MeasureSpec.makeMeasureSpec(box.width, MeasureSpec.EXACTLY)
        panel.measure(width, MeasureSpec.makeMeasureSpec(box.height, MeasureSpec.EXACTLY))
        controls?.measure(width, MeasureSpec.makeMeasureSpec(current.handle, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!active) return super.onLayout(changed, left, top, right, bottom)
        panel.layout(box.left, box.top, box.right, box.bottom)
        controls?.let { it.layout(box.left, box.bottom - it.measuredHeight, box.right, box.bottom) }
    }

    fun setInsets(out: InputMethodService.Insets) {
        getLocationInWindow(location)
        val end = ime.window.window?.decorView?.height?.takeIf { it > 0 } ?: location[1] + height
        out.contentTopInsets = end
        out.visibleTopInsets = end
        out.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        val x = location[0] + box.left
        val y = location[1] + box.top
        out.touchableRegion.set(x, y, x + box.width, y + box.height)
        if (editing) {
            val radius = (12 * d).roundToInt()
            for (i in 0..3) {
                val cx = if (i % 2 == 0) x else x + box.width
                val cy = if (i < 2) y else y + box.height
                out.touchableRegion.union(Rect(cx - radius, cy - radius, cx + radius, cy + radius))
            }
        }
    }

    private fun edit(value: Boolean) {
        removeCallbacks(endEdit)
        if (value) postDelayed(endEdit, 4500)
        if (value == editing) return
        editing = value
        controls?.editing(value)
        // Android recomputes the permitted touch region during traversal.
        requestLayout()
        invalidate()
    }

    private fun reset() {
        remember(FloatingPlacement())
        edit(true)
        requestLayout()
    }

    private fun changeSize(larger: Boolean) {
        val model = geometry ?: return
        val sign = if (larger) 1 else -1
        val current = model.save(box, placement)
        val next = current.copy(width = current.width + 24 * sign, pitch = current.pitch + 4 * sign)
        remember(model.save(model.restore(next), current))
        edit(true)
        requestLayout()
    }

    private data class Drag(val box: FloatingBox, val edge: FloatingEdge, val id: Int, val x: Float, val y: Float)
    private var drag: Drag? = null

    private fun cancelDrag() {
        drag = null
        if (snap) controls?.docking(false)
        snap = false
    }

    private fun edge(x: Float, y: Float): FloatingEdge? {
        if (editing) {
            val left = abs(x - box.left) < 19 * d
            val right = abs(x - box.right) < 19 * d
            val top = abs(y - box.top) < 19 * d
            val bottom = abs(y - box.bottom) < 19 * d
            if (left && top) return FloatingEdge.TOP_LEFT
            if (right && top) return FloatingEdge.TOP_RIGHT
            if (left && bottom) return FloatingEdge.BOTTOM_LEFT
            if (right && bottom) return FloatingEdge.BOTTOM_RIGHT
        }
        val row = controls ?: return null
        if (y >= row.top && y < row.bottom && row.moving(x - box.left)) return FloatingEdge.MOVE
        return null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!active) return super.dispatchTouchEvent(event)
        val model = geometry ?: return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val side = edge(event.x, event.y)
            if (side == null) {
                if (event.y < (controls?.top ?: box.bottom)) edit(false)
                return super.dispatchTouchEvent(event)
            }
            drag = Drag(box, side, event.getPointerId(0), event.x, event.y)
            edit(true)
            return true
        }
        val start = drag ?: return super.dispatchTouchEvent(event)
        val index = event.findPointerIndex(start.id)
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || index == -1) {
            cancelDrag()
            edit(false)
            requestLayout()
            return true
        }
        val dx = (event.getX(index) - start.x).roundToInt()
        val dy = (event.getY(index) - start.y).roundToInt()
        if (maxOf(abs(dx), abs(dy)) > slop || start.box != box) {
            box = model.drag(start.box, start.edge, dx, dy)
            val docking = model.docking(start.box, start.edge, dy)
            if (snap != docking) {
                snap = docking
                controls?.docking(snap)
            }
            requestLayout()
            invalidate()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_POINTER_UP && index == event.actionIndex) {
            val pin = snap
            if (box != start.box && !pin) remember(model.save(box, placement))
            cancelDrag()
            if (pin) toggle() else edit(true)
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (active && editing) controls?.corners(canvas, box)
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        edit(false)
        super.onDetachedFromWindow()
    }
}
