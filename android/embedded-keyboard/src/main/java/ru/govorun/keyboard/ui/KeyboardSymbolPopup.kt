package ru.govorun.keyboard.ui

import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.SymbolVariants

/** A non-focusable IME subwindow: the editor keeps focus while the held finger selects a symbol. */
internal class KeyboardSymbolPopup(private val source: KeyboardSurface, private val commit: (String) -> Unit) {
    private var window: PopupWindow? = null
    private lateinit var popupColors: KeyboardOverlayStyle
    private val rows = mutableListOf<List<TextView>>()
    private var selected: TextView? = null
    private var defaultButton: TextView? = null
    private var defaultRowIndex = 0
    private var defaultColumn = 0
    private val anchor = RectF()
    private val location = IntArray(2)
    val isShowing get() = window?.isShowing == true

    fun show(key: KeyArea, choices: SymbolVariants, upper: Boolean): Boolean {
        dismiss()
        if (!source.isAttachedToWindow) return false
        val density = source.resources.displayMetrics.density
        val multipleRows = choices.rows.size > 1
        val padding = ((if (multipleRows) 11 else 13) * density).roundToInt()
        val margin = (4 * density).roundToInt()
        val cellDp = if (multipleRows) 40 else 44
        source.getLocationOnScreen(location)
        val availableWidth = source.width - 2 * (margin + padding)
        val ideal = (cellDp * density).roundToInt()
        val customGrid = multipleRows && key.value.startsWith(LITERAL_KEY) && choices.rows.sumOf { it.size } > 8
        val availableHeight = if (customGrid) {
            location[1] + key.rect.top.toInt() - source.windowContentTop - 2 * (margin + padding)
        } else Int.MAX_VALUE
        val variants = if (customGrid) choices.fitAboveKey(availableWidth, availableHeight, ideal) else choices
        val columns = variants.rows.maxOf { it.size }
        val cell = minOf(ideal, availableWidth / columns, availableHeight / variants.rows.size)
        if (cell <= 0) return false
        popupColors = KeyboardOverlayStyle.resolve(source.context)
        val body = LinearLayout(source.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(padding, padding, padding, padding)
            accessibilityPaneTitle = "Дополнительные символы"
        }
        variants.rows.forEach { values ->
            val row = LinearLayout(source.context)
            rows.add(values.map { value ->
                val button = TextView(source.context).apply {
                    tag = value
                    text = if (upper) value.uppercase() else value
                    contentDescription = value
                    typeface = KeyboardTypography.typeface(context)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    includeFontPadding = false
                    setTextColor(popupColors.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(28 * density, cell * .68f))
                    setOnClickListener { dismiss(); commit(value) }
                }
                row.addView(button, LinearLayout.LayoutParams(cell, cell))
                button
            })
            body.addView(row)
        }
        val width = columns * cell + 2 * padding
        val height = variants.rows.size * cell + 2 * padding
        val popup = KeyboardWindows.gesture(body, width, height,
            popupColors, touchable = true).apply {
            setOnDismissListener {
                if (window === this) this@KeyboardSymbolPopup.dismiss()
                (source.overlayHost ?: source).invalidate()
            }
        }
        anchor.set(key.rect)
        defaultRowIndex = variants.rows.indexOfFirst { variants.default in it }
        val defaultRow = variants.rows[defaultRowIndex]
        defaultColumn = defaultRow.indexOf(variants.default)
        val column = defaultColumn + (columns - defaultRow.size) / 2f
        val minX = location[0] + margin
        val maxX = (location[0] + source.width - width - margin).coerceAtLeast(minX)
        val x = (location[0] + key.rect.centerX() - padding - (column + .5f) * cell)
            .roundToInt().coerceIn(minX, maxX)
        val y = (location[1] + key.rect.top - height - margin).roundToInt().coerceAtLeast(padding)
        window = popup
        try {
            popup.showAtLocation(source, Gravity.TOP or Gravity.LEFT, x, y)
        } catch (_: WindowManager.BadTokenException) {
            dismiss()
            return false
        }
        defaultButton = rows[defaultRowIndex][defaultColumn]
        select(defaultButton)
        return true
    }

    fun move(x: Float, y: Float) {
        val initial = defaultButton ?: return
        if (initial.width == 0) {
            select(initial.takeIf { anchor.contains(x, y) })
            return
        }
        source.getLocationOnScreen(location)
        val screenX = location[0] + x
        val screenY = location[1] + y

        var outerRow = rows.first()
        for (row in rows) {
            val first = row.first()
            first.getLocationOnScreen(location)
            val rowTop = location[1]
            if (screenY >= rowTop + first.height / 2f) outerRow = row
            if (screenY >= rowTop && screenY < rowTop + first.height) {
                val column = popupColumnAt(screenX, location[0], first.width)
                val direct = row.getOrNull(column)
                if (direct != null) {
                    select(direct)
                    return
                }
            }
        }

        val lastRowStart = rows.last().first()
        lastRowStart.getLocationOnScreen(location)
        if (screenY < location[1] + lastRowStart.height) {
            val top = rows.first().first()
            top.getLocationOnScreen(location)
            if (screenY < location[1] - anchor.height()) {
                select(null)
                return
            }
            // Along the outside edge, move down to the next row at its center line.
            val first = outerRow.first()
            first.getLocationOnScreen(location)
            select(outerRow.dragTarget(popupColumnAt(screenX, location[0], first.width), screenX))
            return
        }

        // Keep the hold and downward cancellation stable near a screen edge.
        val inKeyColumn = x >= anchor.left && x < anchor.right
        if (inKeyColumn && y >= anchor.top && abs(x - source.downX) <= source.touchSlop) {
            select(initial.takeIf { y <= anchor.bottom })
            return
        }
        val row = rows[defaultRowIndex]
        val column = popupDragColumn(x, anchor.centerX(), anchor.width(), source.width, defaultColumn, row.size)
        val target = row.dragTarget(column, screenX)
        if (y > anchor.bottom && (target === initial || y > anchor.bottom + initial.height * .7f)) {
            select(null)
            return
        }
        select(target)
    }

    private fun List<TextView>.dragTarget(column: Int, screenX: Float): TextView? {
        getOrNull(column)?.let { return it }
        if (size == 1) return null
        val first = first()
        first.getLocationOnScreen(location)
        return if (withinPopupDragWidth(screenX, location[0], first.width, size)) this[column.coerceIn(indices)] else null
    }

    fun finish(x: Float, y: Float) {
        move(x, y)
        val value = selected?.tag as? String
        dismiss()
        if (value != null) commit(value)
    }

    fun dismiss() {
        val popup = window
        window = null
        rows.clear()
        selected = null
        defaultButton = null
        popup?.dismiss()
    }

    private fun select(next: TextView?) {
        if (selected === next) return
        selected?.apply {
            isSelected = false
            setTextColor(popupColors.text)
            background = null
        }
        selected = next
        next?.apply {
            isSelected = true
            setTextColor(popupColors.onSelection)
            val side = layoutParams.width
            background = GradientDrawable().apply {
                cornerRadius = KeyboardOverlayStyle.radius(source.resources.displayMetrics.density, side, side)
                setColor(popupColors.selection)
            }
        }
    }
}

/** Project a horizontal drag onto the default row, allowing room for cells near either screen edge. */
internal fun popupDragColumn(x: Float, center: Float, keyWidth: Float, width: Int, defaultColumn: Int, count: Int): Int {
    val distance = x - center
    val cellsOnSide = if (distance < 0f) defaultColumn else count - defaultColumn - 1
    val room = if (distance < 0f) center else width - center
    val pitch = if (cellsOnSide == 0) keyWidth else minOf(keyWidth, room / (cellsOnSide + .5f))
    return defaultColumn + floor(distance / pitch + .5f).toInt()
}

private fun popupColumnAt(x: Float, left: Int, cellWidth: Int): Int = floor((x - left) / cellWidth).toInt()

/** A bounded extension of the outer cells, calibrated against a drag beyond the visible menu. */
internal fun withinPopupDragWidth(x: Float, left: Int, cellWidth: Int, count: Int): Boolean {
    val margin = cellWidth * 1.8f
    val right = left + count * cellWidth
    return x >= left - margin && x < right + margin
}
