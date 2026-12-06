package ru.govorun.keyboard.ui

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.graphics.ColorUtils
import kotlin.math.hypot
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardHeader

internal const val FLOATING_LANDSCAPE_DOCK = "keyboard_floating_landscape_dock"
internal const val LANDSCAPE_DOCK_FLOATING = "landscape_dock_floating"
internal const val FLOATING_AUTO_COLLAPSE = "keyboard_floating_auto_collapse"
internal const val COMPACT_IN_LANDSCAPE = "keyboard_compact_in_landscape"
internal const val FLOATING_DOCK_WIDTH_DP = 248
private fun compactDockPreferencePrefix(resources: Resources) =
    if (KeyboardGeometry.landscape(resources)) "landscape_dock_" else "portrait_dock_"

/** Places the compact dock inside the usable part of the IME window. */
internal class FloatingKeyboardDock(private val header: KeyboardHeader) {
    private val prefs get() = Appearance.prefs(header.context)
    private val density get() = header.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(header.context).scaledTouchSlop
    private val inset get() = (8 * density).roundToInt()
    private val dockedLength get() = (FLOATING_DOCK_WIDTH_DP * density).roundToInt()
    val length get() = when {
        collapsed -> thickness
        else -> dockedLength
    }
    private val thickness get() = (DOCKED_COMPACT_HEIGHT_DP * density).roundToInt()
    var movable = false
        private set
    var collapsed = false
        private set
    var autoCollapse = true
        private set
    val touching get() = start != null

    fun setCollapsed(value: Boolean): Boolean {
        if (!movable || collapsed == value || value && !autoCollapse) return false
        collapsed = value
        header.requestLayout()
        return true
    }

    private var shortBottom = false
    private var placement = compactDockPreferencePrefix(header.resources)
    private var side = prefs.getBoolean(placement + "vertical", false)
    private var x = savedFraction(placement + "x")
    private var y = savedFraction(placement + "y")
    private var bottomX = savedFraction(placement + "bottom_x")

    private val origin = Rect()
    private val dragBounds = Rect()
    private val lastTouchBounds = Rect()
    private val windowLocation = IntArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var start: PointF? = null
    private var dragFromDown = false
    private var moving = false
    private var drop: Drop? = null

    private data class Drop(val bounds: Rect, val vertical: Boolean = false, val bottom: Boolean = false)

    private fun savedFraction(key: String) =
        prefs.getFloat(key, 1f).takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f

    fun configure(canMove: Boolean, compactBottom: Boolean): Boolean {
        val current = compactDockPreferencePrefix(header.resources)
        val auto = prefs.getBoolean(FLOATING_AUTO_COLLAPSE, true)
        if (movable == canMove && shortBottom == compactBottom && placement == current && autoCollapse == auto) return false
        if (!canMove || placement != current) clearDrag()
        if (placement != current) {
            placement = current
            side = prefs.getBoolean(placement + "vertical", false)
            x = savedFraction(placement + "x")
            y = savedFraction(placement + "y")
            bottomX = savedFraction(placement + "bottom_x")
        }
        if (canMove != movable || autoCollapse != auto) collapsed = canMove && auto
        autoCollapse = auto
        movable = canMove
        shortBottom = compactBottom
        return true
    }

    fun horizontalWidth(availableWidth: Int) = minOf(length, (availableWidth - 2 * inset).coerceAtLeast(0))

    fun isVertical(availableWidth: Int, availableHeight: Int) =
        movable && side && availableWidth - 2 * inset >= thickness && availableHeight - 2 * inset >= dockedLength

    private fun safeArea(parent: View) = Rect(
        parent.paddingLeft + inset, parent.paddingTop + inset,
        parent.width - parent.paddingRight - inset, parent.height - parent.paddingBottom - inset,
    )

    fun place(verticalDock: Boolean) {
        val parent = header.parent as? View ?: return
        val area = safeArea(parent)
        val horizontal = (area.width() - header.width).coerceAtLeast(0)
        val vertical = (area.height() - header.height).coerceAtLeast(0)
        val left = when {
            moving -> dragBounds.left.coerceIn(area.left, area.left + horizontal)
            collapsed && !verticalDock -> collapsedPosition(horizontal, area.width(), header.width, x) + area.left
            else -> area.left + (horizontal * (if (movable) x else bottomX)).roundToInt()
        }
        val top = when {
            moving -> dragBounds.top.coerceIn(area.top, area.top + vertical)
            collapsed && verticalDock -> collapsedPosition(vertical, area.height(), header.height, y) + area.top
            else -> area.top + (vertical * (if (movable) y else 1f)).roundToInt()
        }
        header.translationX = (left - header.left).toFloat()
        header.translationY = (top - header.top).toFloat()
        header.getLocationInWindow(windowLocation)
        val windowLeft = windowLocation[0]
        val windowTop = windowLocation[1]
        if (lastTouchBounds.left != windowLeft || lastTouchBounds.top != windowTop ||
            lastTouchBounds.width() != header.width || lastTouchBounds.height() != header.height) {
            lastTouchBounds.set(windowLeft, windowTop, windowLeft + header.width, windowTop + header.height)
            // Publish the new touch region after this layout has positioned the dock.
            header.post { header.requestApplyInsets() }
        }
    }

    private fun birdOffset(span: Int) = span / 2

    private fun collapsedPosition(travel: Int, area: Int, size: Int, fraction: Float): Int {
        val expanded = minOf(dockedLength, area)
        val start = ((area - expanded) * fraction).roundToInt()
        return (start + birdOffset(expanded) - size / 2).coerceIn(0, travel)
    }

    fun detach() {
        clearDrag()
        lastTouchBounds.setEmpty()
        header.translationX = 0f
        header.translationY = 0f
    }

    fun rememberNearestBottomSlot() {
        if (!shortBottom) return
        val parent = header.parent as? View ?: return
        val area = safeArea(parent)
        val halfWidth = minOf(dockedLength, area.width()) / 2f
        val center = header.x + header.width / 2f
        val span = (area.width() - 2 * halfWidth).coerceAtLeast(1f)
        val fraction = (center - area.left - halfWidth) / span
        bottomX = (fraction.coerceIn(0f, 1f) * 2).roundToInt() / 2f
        prefs.edit().putFloat(placement + "bottom_x", bottomX).apply()
    }

    fun dispatchTouch(
        event: MotionEvent,
        canDrag: Boolean,
        undock: () -> Unit,
        returnBottom: () -> Unit,
        dispatchButtons: (MotionEvent) -> Boolean,
    ): Boolean {
        if (!canDrag && !moving) {
            clearDrag()
            return dispatchButtons(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearDrag()
                start = PointF(event.rawX, event.rawY)
                dragFromDown = !header.isFloatingControlAt(event.x, event.y)
                val left = header.x.roundToInt()
                val top = header.y.roundToInt()
                origin.set(left, top, left + header.width, top + header.height)
                dispatchButtons(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val initial = start ?: return true
                val dx = event.rawX - initial.x
                val dy = event.rawY - initial.y
                if (!dragFromDown || !moving && hypot(dx, dy) <= touchSlop) {
                    dispatchButtons(event)
                    return true
                }
                if (!moving) cancelButtons(event, dispatchButtons)
                if (!canDrag) {
                    cancelDrag()
                    return true
                }
                move(dx.roundToInt(), dy.roundToInt())
            }
            MotionEvent.ACTION_UP -> {
                val initial = start ?: return true
                val dx = event.rawX - initial.x
                val dy = event.rawY - initial.y
                when {
                    event.flags and MotionEvent.FLAG_CANCELED != 0 -> {
                        if (!moving) cancelButtons(event, dispatchButtons)
                        cancelDrag()
                    }
                    moving -> {
                        move(dx.roundToInt(), dy.roundToInt())
                        val target = drop
                        clearDrag()
                        if (target?.bottom == true) returnBottom()
                        else if (target != null) {
                            commit(target)
                            if (!movable) undock()
                        }
                    }
                    else -> {
                        val sendToButton = !dragFromDown || hypot(dx, dy) <= touchSlop
                        clearDrag()
                        if (sendToButton) dispatchButtons(event)
                        else cancelButtons(event, dispatchButtons)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (start != null && !moving) cancelButtons(event, dispatchButtons)
                cancelDrag()
            }
        }
        return true
    }

    private fun cancelButtons(event: MotionEvent, dispatch: (MotionEvent) -> Boolean) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        try { dispatch(cancel) } finally { cancel.recycle() }
    }

    fun cancelMove() {
        if (moving) cancelDrag()
    }

    private fun cancelDrag() {
        if (start == null) return
        clearDrag()
        header.placeFloatingDock()
        header.requestLayout()
    }

    private fun clearDrag() {
        start = null
        dragFromDown = false
        moving = false
        if (drop != null) (header.parent as? View)?.invalidate()
        drop = null
    }

    private fun move(dx: Int, dy: Int) {
        val parent = header.parent as? View ?: return
        val area = safeArea(parent)
        if (area.isEmpty) return
        moving = true
        val left = (origin.left + dx).coerceIn(area.left, (area.right - origin.width()).coerceAtLeast(area.left))
        val top = (origin.top + dy).coerceIn(area.top, (area.bottom - origin.height()).coerceAtLeast(area.top))
        dragBounds.set(left, top, left + origin.width(), top + origin.height())
        drop = target(parent, area, dy)
        header.placeFloatingDock()
        parent.invalidate()
        // WindowManager consumes the touchable region on the next traversal.
        parent.requestLayout()
    }

    private fun target(parent: View, area: Rect, dy: Int): Drop {
        val magnet = 32 * density
        val wide = minOf(dockedLength, area.width())
        val tall = minOf(thickness, area.height())
        val centerX = dragBounds.centerX()
        val centerY = dragBounds.centerY()
        val horizontalX = (centerX - birdOffset(wide)).coerceIn(area.left, area.right - wide)
        val horizontalY = (centerY - tall / 2).coerceIn(area.top, area.bottom - tall)
        if (area.bottom - dragBounds.bottom <= magnet) {
            if (KeyboardGeometry.landscape(header.resources)) {
                val left = listOf(area.left, area.centerX() - wide / 2, area.right - wide)
                    .minBy { kotlin.math.abs(horizontalX - it) }
                return Drop(Rect(left, area.bottom - tall, left + wide, area.bottom))
            }
            if (dy > touchSlop) return Drop(dockedCompactBounds(parent), bottom = true)
        }
        if (dy < -touchSlop && dragBounds.top - area.top <= magnet) {
            return Drop(Rect(horizontalX, area.top, horizontalX + wide, area.top + tall))
        }
        val leftGap = dragBounds.left - area.left
        val rightGap = area.right - dragBounds.right
        if (minOf(leftGap, rightGap) <= magnet) {
            val vertical = area.height() >= dockedLength && area.width() >= thickness
            val w = if (vertical) thickness else wide
            val h = if (vertical) dockedLength else tall
            val x = if (leftGap <= rightGap) area.left else area.right - w
            val y = (centerY - if (vertical) birdOffset(h) else h / 2).coerceIn(area.top, area.bottom - h)
            return Drop(Rect(x, y, x + w, y + h), vertical = vertical)
        }
        return Drop(Rect(horizontalX, horizontalY, horizontalX + wide, horizontalY + tall))
    }

    fun drawPreview(canvas: Canvas) {
        val bounds = drop?.bounds ?: return
        if (bounds == dragBounds) return
        val accent = Appearance.palette(header.context).accent
        val radius = minOf(bounds.width(), bounds.height()) / 2f
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(accent, 72)
        canvas.drawRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
            radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * density
        paint.color = accent
        canvas.drawRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
            radius, radius, paint)
    }

    private fun commit(target: Drop) {
        val parent = header.parent as? View ?: return
        val area = safeArea(parent)
        val bounds = target.bounds
        x = ((bounds.left - area.left).toFloat() / (area.width() - bounds.width()).coerceAtLeast(1)).coerceIn(0f, 1f)
        y = ((bounds.top - area.top).toFloat() / (area.height() - bounds.height()).coerceAtLeast(1)).coerceIn(0f, 1f)
        side = target.vertical
        savePosition()
        header.requestLayout()
    }

    private fun savePosition() {
        prefs.edit().putFloat(placement + "x", x).putFloat(placement + "y", y)
            .putBoolean(placement + "vertical", side).apply()
    }
}
