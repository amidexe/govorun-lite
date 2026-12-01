package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.ceil
import kotlin.math.floor
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R

internal class KeyboardEmojiPanel(private val context: Context) {
    private data class Tab(val id: String, val title: String, val items: List<String>)
    private data class Shelf(val title: String?, val items: List<String>)
    private data class Cell(val key: KeyArea, val face: RectF)
    private data class Heading(val text: String, val x: Float, val y: Float)

    private val catalog by lazy { KeyboardEmojiCatalog.load(context.assets) }
    private val prefs = KeyboardEmojiPreferences(context)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clearFade = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val icons = KeyboardIcons(context)
    private var current = FAVORITES
    private var tabs = emptyList<Tab>()
    private var shelves = emptyList<Shelf>()
    private var pinned = emptySet<String>()
    private var ordered = emptyList<String>()
    private val tabCells = mutableListOf<Cell>()
    private val gridCells = mutableListOf<Cell>()
    private val headings = mutableListOf<Heading>()
    private val controls = mutableListOf<Cell>()
    private val tabStrip = RectF()
    private val grid = RectF()
    private var tabOffset = 0f
    private var gridOffset = 0f
    private var tabLimit = 0f
    private var gridLimit = 0f
    private var fontSize = 0f
    private var unit = 0f
    private var row = 0f
    private val emojiSize get() = minOf(29 * unit, row * .73f)
    private var typeface = Typeface.DEFAULT
    private var revealSelectedTab = false

    fun open() {
        current = FAVORITES
        refresh()
        if (pinned.isEmpty()) current = tabs.getOrNull(1)?.id ?: FAVORITES
        tabOffset = 0f
        gridOffset = 0f
        revealSelectedTab = true
        refresh()
    }

    fun refresh() {
        val hidden = prefs.hidden
        val builtIn = EmojiCategory.entries.filterNot { it.id in hidden }
            .map { Tab(it.id, it.tabTitle, catalog.categoryItems(it)) }.filter { it.items.isNotEmpty() }
        val collections = prefs.collections.filter { it.enabled }
        val custom = collections.map { Tab(it.id, it.title, supported(it.items)) }.filter { it.items.isNotEmpty() }
        tabs = listOf(Tab(FAVORITES, "Закреплённые и недавние", emptyList())) + builtIn + custom
        if (tabs.none { it.id == current }) {
            current = tabs.getOrNull(1)?.id ?: FAVORITES
            gridOffset = 0f
            revealSelectedTab = true
        }
        val favorites = supported(prefs.pins)
        pinned = favorites.toSet()
        ordered = when (current) {
            FAVORITES -> favorites
            else -> custom.firstOrNull { it.id == current }?.items.orEmpty()
        }
        shelves = if (current == FAVORITES) {
            val recent = supported(prefs.recent).filterNot { it in pinned }
            buildList {
                if (favorites.isNotEmpty()) add(Shelf("Закреплённые", favorites))
                if (recent.isNotEmpty()) add(Shelf("Недавние", recent))
            }
        } else listOf(Shelf(null, tabs.first { it.id == current }.items))
    }

    private fun supported(values: List<String>) = values.filter { it in catalog.byText }

    fun layout(keys: MutableList<KeyArea>, width: Float, height: Float, unit: Float, fontSize: Float, typeface: Typeface) {
        this.unit = unit
        this.fontSize = fontSize
        this.typeface = typeface
        tabCells.clear()
        gridCells.clear()
        headings.clear()
        controls.clear()
        val tabHeight = minOf(40 * unit, height / 4)
        val actionHeight = minOf(44 * unit, height / 4)
        tabStrip.set(0f, 0f, width, tabHeight)
        grid.set(0f, tabHeight, width, height)
        val actionWidth = minOf(44 * unit, width / 4)
        controls += cell("АБВ", 0f, height - actionHeight, actionWidth, height)
        controls += cell("⌫", width - actionWidth, height - actionHeight, width, height)
        layoutTabs()
        layoutGrid()
        keys.addAll(tabCells.map { it.key })
        keys.addAll(gridCells.map { it.key })
        keys.addAll(controls.map { it.key })
    }

    private fun layoutTabs() {
        paint.typeface = typeface
        paint.textSize = fontSize
        val widths = tabs.map { tab ->
            if (tab.id == FAVORITES) 44 * unit else
                (paint.measureText(tab.title) + 24 * unit).coerceIn(46 * unit, (tabStrip.width() - 14 * unit).coerceAtLeast(46 * unit))
        }
        val gap = 3 * unit
        val start = 7 * unit
        tabLimit = (2 * start + widths.sum() + gap * (tabs.size - 1) - tabStrip.width()).coerceAtLeast(0f)
        if (revealSelectedTab) {
            val selected = tabs.indexOfFirst { it.id == current }.coerceAtLeast(0)
            val left = start + widths.take(selected).sum() + gap * selected
            if (left < tabOffset) tabOffset = left - start
            if (left + widths[selected] > tabOffset + tabStrip.width()) tabOffset = left + widths[selected] - tabStrip.width() + start
            revealSelectedTab = false
        }
        tabOffset = tabOffset.coerceIn(0f, tabLimit)
        var x = start - tabOffset
        tabs.forEachIndexed { index, tab ->
            val right = x + widths[index]
            clipped(TAB + tab.id, x, 0f, right, tabStrip.bottom, tabStrip)?.let(tabCells::add)
            x = right + gap
        }
    }

    private fun layoutGrid() {
        val landscape = KeyboardGeometry.landscape(context.resources)
        val sideBySide = landscape && current == FAVORITES && shelves.size > 1
        val shelfWidth = if (sideBySide) grid.width() / shelves.size else grid.width()
        val columns = (shelfWidth / (41 * unit)).toInt().coerceAtLeast(1)
        val cellWidth = shelfWidth / columns
        row = minOf(cellWidth, 44 * unit)
        if (!landscape) row = minOf(row, (grid.height() / 6).coerceAtLeast(36 * unit))
        val labelHeight = 23 * unit
        fun rows(shelf: Shelf) = (shelf.items.size + columns - 1) / columns
        val shelfHeights = shelves.map { rows(it) * row + if (it.title == null) 0f else labelHeight }
        val contentHeight = if (sideBySide) shelfHeights.max() else shelfHeights.sum()
        val safeHeight = controls.first().face.top - grid.top
        gridLimit = (contentHeight - safeHeight).coerceAtLeast(0f)
        gridOffset = gridOffset.coerceIn(0f, gridLimit)
        var top = grid.top - gridOffset
        for ((index, shelf) in shelves.withIndex()) {
            val left = if (sideBySide) index * shelfWidth else 0f
            if (sideBySide) top = grid.top - gridOffset
            if (shelf.title != null) {
                if (top + labelHeight > grid.top && top < grid.bottom) headings += Heading(shelf.title, left + 12 * unit, top + labelHeight / 2f)
                top += labelHeight
            }
            val first = floor((grid.top - top) / row).toInt().coerceAtLeast(0)
            val last = ceil((grid.bottom - top) / row).toInt().coerceAtMost(rows(shelf))
            for (line in first until last) {
                val y = top + line * row
                for (column in 0 until columns) {
                    val value = shelf.items.getOrNull(line * columns + column) ?: break
                    val x = left + column * cellWidth
                    val cell = clipped(value, x, y, x + cellWidth, y + row, grid) ?: continue
                    if (fitAroundActions(cell)) gridCells += cell
                }
            }
            top += rows(shelf) * row
        }
    }

    private fun cell(value: String, l: Float, t: Float, r: Float, b: Float): Cell {
        val rect = RectF(l, t, r, b)
        return Cell(KeyArea(value, RectF(rect)), rect)
    }

    private fun clipped(value: String, l: Float, t: Float, r: Float, b: Float, area: RectF) =
        cell(value, l, t, r, b).takeIf { it.key.rect.intersect(area) }

    private fun fitAroundActions(cell: Cell): Boolean {
        val hit = cell.key.rect
        val action = controls.firstOrNull { RectF.intersects(it.face, hit) }?.face ?: return true
        val x = cell.face.centerX()
        val radius = emojiSize * .57f
        // Keep complete glyphs around the corner controls. The last row can scroll above both.
        when {
            cell.face.centerY() + radius <= action.top -> hit.bottom = action.top
            x - radius >= action.right -> hit.left = action.right
            x + radius <= action.left -> hit.right = action.left
            else -> return false
        }
        return !hit.isEmpty
    }

    fun draw(canvas: Canvas, p: Palette, down: KeyArea?) {
        val gradient = keyboardTheme(context)?.gradientEnd(p.background) != null
        if (!gradient) {
            paint.color = p.background
            canvas.drawRect(0f, 0f, tabStrip.width(), controls.firstOrNull()?.face?.bottom ?: 0f, paint)
        }
        val fade = gridOffset < gridLimit
        paint.typeface = typeface
        paint.textSize = fontSize
        canvas.save()
        canvas.clipRect(tabStrip)
        for ((key, face) in tabCells) {
            val selected = isSelected(key.value)
            if (selected || key === down) keyFill(canvas, face, if (key === down) p.pressed else p.special)
            if (key.value == FAVORITES_TAB) icons.draw(canvas, R.drawable.ic_emoji_pin, face, p.text, 22 * unit)
            else label(canvas, TextUtils.ellipsize(description(key.value), paint,
                (face.width() - 16 * unit).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString(), face.centerX(), face.centerY(), p.text)
        }
        canvas.restore()
        val gridLayer = if (fade && gradient) canvas.saveLayer(grid, null) else canvas.save()
        canvas.clipRect(grid)
        for (control in controls) canvas.clipOutRect(control.face)
        paint.textSize = 12 * unit
        for (heading in headings) {
            paint.textAlign = Paint.Align.LEFT
            paint.color = p.muted
            canvas.drawText(heading.text, heading.x, heading.y + KeyboardTypography.inkCenterOffset(paint, heading.text), paint)
        }
        if (shelves.isEmpty()) {
            label(canvas, "Удержите эмодзи, чтобы закрепить", grid.centerX(), grid.centerY(), p.muted)
        }
        paint.typeface = Typeface.DEFAULT
        paint.textSize = emojiSize
        for ((key, face) in gridCells) {
            if (key === down || current == FAVORITES && isPinned(key.value)) {
                keyFill(canvas, face, if (key === down) p.pressed else p.special)
            }
            label(canvas, key.value, face.centerX(), face.centerY(), p.text)
            if (current != FAVORITES && isPinned(key.value)) {
                paint.color = p.muted
                canvas.drawCircle(face.right - 5 * unit, face.bottom - 5 * unit, 2 * unit, paint)
            }
        }
        if (fade && gradient) drawGridFade(canvas, Color.WHITE, revealBg = true)
        canvas.restoreToCount(gridLayer)
        if (fade && !gradient) drawGridFade(canvas, p.background, revealBg = false)
        for ((key, face) in controls) {
            if (key === down) keyFill(canvas, face, p.pressed)
            val icon = if (key.value == "⌫") R.drawable.ic_backspace else R.drawable.ic_emoji_letters
            icons.draw(canvas, icon, face, p.muted, KeyboardIcons.KEY_SIZE * unit)
        }
    }

    private fun drawGridFade(canvas: Canvas, color: Int, revealBg: Boolean) {
        val fadeTop = grid.bottom - 22 * unit
        paint.shader = LinearGradient(0f, fadeTop, 0f, grid.bottom, color and 0x00ffffff, color, Shader.TileMode.CLAMP)
        paint.xfermode = if (revealBg) clearFade else null
        canvas.drawRect(grid.left, fadeTop, grid.right, grid.bottom, paint)
        paint.xfermode = null
        paint.shader = null
    }

    private fun keyFill(canvas: Canvas, face: RectF, color: Int) {
        paint.color = color
        val body = RectF(face).apply { inset(2 * unit, 3 * unit) }
        canvas.drawRoundRect(body, 6 * unit, 6 * unit, paint)
    }

    private fun label(canvas: Canvas, value: String, x: Float, y: Float, color: Int) {
        paint.color = color
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(value, x, y + KeyboardTypography.inkCenterOffset(paint, value), paint)
    }

    fun isTab(value: String) = value.startsWith(TAB)
    fun isSelected(value: String) = value == TAB + current
    fun description(value: String) = when {
        isTab(value) -> tabs.firstOrNull { TAB + it.id == value }?.title ?: value
        value == "АБВ" -> "К буквам"
        value == "⌫" -> "Удалить"
        else -> value
    }
    fun canPin(value: String) = value in catalog.byText
    fun isPinned(value: String) = value in pinned
    fun canReorder(value: String) = value in ordered
    fun togglePin(value: String) { if (canPin(value)) prefs.togglePin(value) }
    fun record(value: String) { if (canPin(value)) prefs.record(value) }

    fun move(value: String, target: String) {
        val next = moveEmojiItem(ordered, value, target)
        if (next == ordered) return
        if (current == FAVORITES) prefs.setPins(moveEmojiItem(prefs.pins, value, target))
        else prefs.collections.firstOrNull { it.id == current }?.let { collection ->
            prefs.saveCollection(collection.copy(items = moveEmojiItem(collection.items, value, target)))
        }
    }

    fun select(value: String): Boolean {
        if (!isTab(value)) return false
        val id = value.removePrefix(TAB)
        if (current != id) {
            current = id
            gridOffset = 0f
        }
        revealSelectedTab = true
        return true
    }

    fun inTabs(x: Float, y: Float) = tabStrip.contains(x, y)
    fun inGrid(x: Float, y: Float) = grid.contains(x, y) && controls.none { it.key.rect.contains(x, y) }
    fun dragEdge(y: Float) = when {
        y in grid.top..(grid.top + 16 * unit) -> -1
        y in (grid.bottom - 16 * unit)..grid.bottom -> 1
        else -> 0
    }

    fun scrollTabs(pixels: Float) = (tabOffset + pixels).coerceIn(0f, tabLimit).let {
        if (it == tabOffset) false else { tabOffset = it; true }
    }
    fun scrollGrid(pixels: Float) = (gridOffset + pixels).coerceIn(0f, gridLimit).let {
        if (it == gridOffset) false else { gridOffset = it; true }
    }
    fun canScroll(value: String, direction: Int) =
        if (isTab(value)) if (direction > 0) tabOffset < tabLimit else tabOffset > 0
        else if (canPin(value)) if (direction > 0) gridOffset < gridLimit else gridOffset > 0
        else false
    fun scroll(value: String, direction: Int) =
        if (isTab(value)) scrollTabs(direction * tabStrip.width() * .75f)
        else if (canPin(value)) scrollGrid(direction * grid.height() * .8f)
        else false

    companion object {
        private const val TAB = "emoji-tab:"
        private const val FAVORITES = "favorites"
        const val FAVORITES_TAB = TAB + FAVORITES
    }
}
