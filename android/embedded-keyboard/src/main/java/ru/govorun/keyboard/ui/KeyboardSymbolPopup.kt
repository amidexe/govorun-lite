package ru.govorun.keyboard.ui

import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.SymbolVariants

/** A non-focusable IME subwindow: the editor keeps focus while the held finger selects a symbol. */
internal class KeyboardSymbolPopup(private val source: KeyboardSurface, private val commit: (String) -> Unit) {
    private var window: PopupWindow? = null
    private val buttons = mutableListOf<TextView>()
    private var selected: TextView? = null
    private val anchor = RectF()
    private val location = IntArray(2)
    val isShowing get() = window?.isShowing == true

    private var mainLayout = false
    var dimKeyboard = false
        private set

    fun show(key: KeyArea, variants: SymbolVariants, letters: Boolean, upper: Boolean): Boolean {
        dismiss()
        if (!source.isAttachedToWindow) return false
        val density = source.resources.displayMetrics.density
        mainLayout = letters
        val multipleRows = variants.rows.size > 1
        val padding = ((if (!letters) 4 else if (multipleRows) 11 else 13) * density).roundToInt()
        val margin = (4 * density).roundToInt()
        val cellDp = if (!letters) 48 else if (multipleRows) 40 else 44
        val columns = variants.rows.maxOf { it.size }
        val cell = minOf((cellDp * density).roundToInt(), (source.width - 2 * (margin + padding)) / columns)
        if (cell <= 0) return false
        val palette = Appearance.palette(source.context)
        val body = LinearLayout(source.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(padding, padding, padding, padding)
            accessibilityPaneTitle = "Дополнительные символы"
        }
        variants.rows.forEach { values ->
            val row = LinearLayout(source.context)
            values.forEach { value ->
                val button = TextView(source.context).apply {
                    tag = value
                    text = if (upper) value.uppercase() else value
                    contentDescription = value
                    typeface = KeyboardTypography.typeface(context)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    includeFontPadding = false
                    if (letters) setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(28 * density, cell * .68f))
                    else {
                        setPadding(padding, padding, padding, padding)
                        setAutoSizeTextTypeUniformWithConfiguration(14, 26, 1, TypedValue.COMPLEX_UNIT_SP)
                    }
                    setOnClickListener { dismiss(); commit(value) }
                }
                buttons.add(button)
                row.addView(button, LinearLayout.LayoutParams(cell, cell))
            }
            body.addView(row)
        }
        val width = columns * cell + 2 * padding
        val height = variants.rows.size * cell + 2 * padding
        val popup = PopupWindow(body, width, height, false).apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(palette.key)
                cornerRadius = if (letters) height / 2f else 12 * density
            })
            elevation = (if (letters) 2 else 8) * density
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
            isOutsideTouchable = true
            setOnDismissListener {
                window = null
                dimKeyboard = false
                buttons.clear()
                selected = null
                (source.overlayHost ?: source).invalidate()
            }
        }
        source.getLocationOnScreen(location)
        anchor.set(key.rect)
        val defaultRow = variants.rows.first { variants.default in it }
        val column = defaultRow.indexOf(variants.default) + (columns - defaultRow.size) / 2f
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
        dimKeyboard = letters && buttons.size > 1
        select(buttons.first { it.tag == variants.default })
        return true
    }

    fun move(x: Float, y: Float) {
        source.getLocationOnScreen(location)
        val screenX = location[0] + x
        val screenY = location[1] + y
        val next = buttons.firstOrNull { button ->
            button.getLocationOnScreen(location)
            screenX >= location[0] && screenX < location[0] + button.width &&
                screenY >= location[1] && screenY < location[1] + button.height
        }
        // Staying over the original key preserves the highlighted default.
        if (next == null && anchor.contains(x, y)) return
        if (next == null && mainLayout && y <= anchor.bottom) {
            // A finger can slide sideways below the popup without covering its symbols.
            val nearest = buttons.lastOrNull { button ->
                button.getLocationOnScreen(location)
                screenX >= location[0] && screenX < location[0] + button.width &&
                    screenY >= location[1] + button.height
            }
            select(nearest)
        } else select(next)
    }

    fun finish(x: Float, y: Float) {
        move(x, y)
        val value = selected?.tag as? String
        dismiss()
        if (value != null) commit(value)
    }

    fun dismiss() {
        window?.dismiss()
        window = null
        buttons.clear()
        selected = null
    }

    private fun select(next: TextView?) {
        if (selected === next) return
        selected = next
        val palette = Appearance.palette(source.context)
        val density = source.resources.displayMetrics.density
        buttons.forEach { button ->
            button.isSelected = button === next
            val color = if (button === next) palette.onAccent else palette.text
            button.setTextColor(color)
            button.background = GradientDrawable().apply {
                cornerRadius = if (mainLayout) 100 * density else 8 * density
                setColor(if (button === next) palette.accent else Color.TRANSPARENT)
            }
        }
    }
}
