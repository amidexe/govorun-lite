package ru.govorun.keyboard.ui

import android.content.Context
import com.product.ui.ProductTokens
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import kotlin.math.ceil
import kotlin.math.floor
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.KeyboardSurface.EmojiDrag
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

internal class KeyboardEmojiPanel(private val context: Context, invalidateFrame: () -> Unit) {
    private data class Section(
        val id: String, val title: String, val icon: Int, val items: List<String>,
        val custom: Boolean = false,
    ) {
        val reorderable get() = id == FAVORITES || custom
    }

    private val catalog by lazy { KeyboardEmojiCatalog.load(context.assets) }
    private val searchableEmoji by lazy { catalog.byText.keys.toList() }
    private val search by lazy { KeyboardEmojiSearch(context.assets) }
    private val prefs = KeyboardEmojiPreferences(context)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clearFade = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val icons = KeyboardIcons(context)
    private var sections = emptyList<Section>()
    private var pins = emptySet<String>()
    private var active = FAVORITES
    private var requestedSection: String? = null
    private val tabCells = mutableListOf<EmojiCell>()
    private val gridCells = mutableListOf<EmojiCell>()
    private val reorderMotion = EmojiReorderMotion(invalidateFrame)
    private val categoryMarker = EmojiCategoryMarker(invalidateFrame)
    private val controls = mutableListOf<EmojiCell>()
    private val tabStrip = RectF()
    private val grid = RectF()
    private val pinHintBounds = RectF()
    private var tabOffset = 0f
    private var tabLimit = 0f
    private var listOffset = 0f
    private var searchOffset = 0f
    private var pinnedOffset = 0f
    private var showRecents = false
    private var showPinHint = false
    private var recentsOpen = false
    private val personalTab get() = active == FAVORITES
    var gridLimit = 0f
        private set
    var gridOffset: Float
        get() = when {
            searching -> searchOffset
            active == FAVORITES -> pinnedOffset
            else -> listOffset
        }
        private set(value) {
            when {
                searching -> searchOffset = value
                active == FAVORITES -> pinnedOffset = value
                else -> listOffset = value
            }
        }
    private var width = 0f
    private var height = 0f
    private var unit = 0f
    private var size = prefs.size
    private val cellUnit get() = if (size == EmojiSize.SMALL) unit else context.resources.displayMetrics.density
    private var row = 0f
    val glyphSize get() = minOf(size.glyphSize * cellUnit, row * .73f, width / columns())
    val searchRowHeight get() = size.searchHeight
    private var fontSize = 0f
    private var typeface = Typeface.DEFAULT
    private var revealSelectedTab = false
    private var query = ""
    private var results = emptyList<String>()
    var searchRussian = true
        private set
    var searchPage = KeyboardPage.LETTERS
        private set
    var searchUpper = false
        private set
    var keyCount = 0
        private set
    var searching = false
        private set

    fun open(historyAllowed: Boolean) {
        searching = false
        recentsOpen = historyAllowed && prefs.showRecents && prefs.recentsExpanded
        pinnedOffset = 0f
        query = ""
        results = emptyList()
        tabOffset = 0f
        listOffset = 0f
        active = if (recentsOpen || prefs.pins.any { it in catalog.byText }) FAVORITES else ""
        requestedSection = null
        revealSelectedTab = true
    }

    fun refresh(historyAllowed: Boolean) {
        size = prefs.size
        showRecents = historyAllowed && prefs.showRecents
        recentsOpen = showRecents && prefs.recentsExpanded
        val savedPins = prefs.pins
        val favorites = supported(savedPins)
        showPinHint = historyAllowed && savedPins.isEmpty() && prefs.pinHintPending
        pins = favorites.toSet()
        val recent = if (showRecents) supported(prefs.recent).filterNot { it in pins } else emptyList()
        val hidden = prefs.hidden
        sections = buildList {
            add(Section(FAVORITES, "Закреплённые", R.drawable.ic_emoji_pin, favorites))
            if (showRecents) add(Section(RECENT, "Недавние", R.drawable.ic_clipboard_clock, recent))
            for (collection in prefs.collections) {
                if (!collection.enabled) continue
                val items = supported(collection.items).pinsFirst(pins)
                if (items.isNotEmpty()) add(Section(collection.id, collection.title, collection.icon(catalog), items, custom = true))
            }
            for (category in EmojiCategory.entries) {
                if (category.id !in hidden) {
                    val items = catalog.categoryItems(category).pinsFirst(pins)
                    if (items.isNotEmpty()) add(Section(category.id, category.title, category.icon, items))
                }
            }
        }
        if (searching) updateResults()
    }
    private fun supported(values: List<String>) = values.filter { it in catalog.byText }

    fun layout(
        keys: MutableList<KeyArea>, width: Float, height: Float, toolbarHeight: Float, resultHeight: Float,
        unit: Float, fontSize: Float, typeface: Typeface, drag: EmojiDrag?,
    ) {
        this.width = width
        this.height = height
        this.unit = unit
        this.fontSize = fontSize
        this.typeface = typeface
        tabCells.clear()
        gridCells.clear()
        controls.clear()
        val barHeight = (toolbarHeight.takeIf { it > 0f } ?: 42 * unit).coerceAtMost(height)
        val iconWidth = minOf(barHeight, 40 * unit, width / 6)
        val closeLeft = width - iconWidth
        if (searching) {
            controls += cell(SEARCH, 6 * unit, 0f, closeLeft - 3 * unit, barHeight)
        } else {
            controls += cell(FAVORITES_TAB, 0f, 0f, iconWidth, barHeight)
            if (showRecents) controls += cell(RECENT_TAB, iconWidth, 0f, 2 * iconWidth, barHeight)
            controls += cell(SEARCH, closeLeft - 2 * iconWidth, 0f, closeLeft - iconWidth, barHeight)
            controls += cell(SETTINGS, closeLeft - iconWidth, 0f, closeLeft, barHeight)
            val left = (if (showRecents) 2 else 1) * iconWidth
            pinHintBounds.set(left + 4 * unit, 0f, closeLeft - 2 * iconWidth - 4 * unit, barHeight)
        }
        controls += cell(CLOSE, closeLeft, 0f, width, barHeight)
        if (searching) {
            row = resultHeight
            grid.set(0f, barHeight, width, barHeight + resultHeight)
        } else {
            val footer = height - minOf(40 * unit, height * .22f)
            val actionWidth = minOf(40 * unit, width * .12f)
            controls += cell("АБВ", 0f, footer, actionWidth, height)
            tabStrip.set(actionWidth, footer, width - actionWidth, height)
            grid.set(0f, barHeight, width, footer)
            val visibleRows = if (KeyboardGeometry.landscape(context.resources)) 3 else size.portraitRows
            val usableRow = grid.height() / visibleRows
            row = minOf(grid.width() / columns(), size.rowHeight * cellUnit, usableRow.coerceAtLeast(26 * cellUnit))
            controls += cell("⌫", width - actionWidth, footer, width, height)
        }
        if (searching) layoutResults() else {
            layoutGrid(drag)
            layoutTabs()
        }
        for (cells in listOf(tabCells, gridCells, controls)) keys.addAll(cells.map { it.key })
        keyCount = keys.size
    }
    private fun columns() = (width / (size.columnWidth * cellUnit)).toInt().coerceAtLeast(1)
    private fun layoutGrid(drag: EmojiDrag?) {
        if (row <= 0f) return
        val columns = columns()
        val cellWidth = width / columns
        val visible = if (personalTab) sections.filter { it.id == FAVORITES || recentsOpen && it.id == RECENT }
            else categorySections()
        var contentHeight = 0f
        fun rows(section: Section) = (section.items.size + columns - 1) / columns
        val offsets = visible.associate { section ->
            val gap = if (section.id == RECENT && contentHeight > 0f && section.items.isNotEmpty()) 6 * unit else 0f
            val start = contentHeight + gap
            contentHeight = start + rows(section) * row
            section.id to start
        }
        gridLimit = maxOf(0f, contentHeight - grid.height(), if (personalTab) 0f else offsets.values.lastOrNull() ?: 0f)
        val requested = requestedSection
        if (requested != null) {
            offsets[requested]?.let { gridOffset = it }
            requestedSection = null
        }
        gridOffset = gridOffset.coerceIn(0f, gridLimit)
        val next = if (personalTab) active else requested
            ?: offsets.entries.lastOrNull { it.value <= gridOffset + .5f }?.key.orEmpty()
        if (next != active) { active = next; revealSelectedTab = true }
        for (section in visible) {
            val target = drag?.target?.takeIf { drag.section == section.id }
            val items = if (drag != null && target != null) moveEmojiItem(section.items, drag.key.value, target)
                else section.items
            val top = grid.top + offsets.getValue(section.id) - gridOffset
            val first = floor((grid.top - top) / row).toInt().coerceAtLeast(0)
            val last = ceil((grid.bottom - top) / row).toInt().coerceAtMost(rows(section))
            for (line in first until last) {
                for (column in 0 until columns) {
                    val index = line * columns + column
                    val item = items.getOrNull(index) ?: break
                    val x = column * cellWidth
                    val y = top + line * row
                    clipped(item, x, y, x + cellWidth, y + row, grid, section.id, section.items[index])?.let(gridCells::add)
                }
            }
        }
    }
    private fun categorySections() = sections.filterNot { it.id == FAVORITES || it.id == RECENT }
    private fun layoutTabs() {
        val categories = categorySections()
        if (categories.isEmpty()) return
        val size = minOf(40 * unit, tabStrip.width() / categories.size).coerceAtLeast(28 * unit)
        tabLimit = (size * categories.size - tabStrip.width()).coerceAtLeast(0f)
        val selected = categories.indexOfFirst { it.id == active }
        categoryMarker.select(selected, size)
        if (revealSelectedTab) {
            val left = size * selected.coerceAtLeast(0)
            if (left < tabOffset) tabOffset = left
            if (left + size > tabOffset + tabStrip.width()) tabOffset = left + size - tabStrip.width()
            revealSelectedTab = false
        }
        tabOffset = tabOffset.coerceIn(0f, tabLimit)
        categories.forEachIndexed { index, section ->
            val x = tabStrip.left + index * size - tabOffset
            clipped(TAB + section.id, x, tabStrip.top, x + size, height, tabStrip)?.let(tabCells::add)
        }
    }
    private fun layoutResults() {
        val cellWidth = width / columns()
        gridLimit = (cellWidth * results.size - width).coerceAtLeast(0f)
        searchOffset = searchOffset.coerceIn(0f, gridLimit)
        val first = floor(searchOffset / cellWidth).toInt()
        val last = ceil((searchOffset + width) / cellWidth).toInt().coerceAtMost(results.size)
        for (index in first until last) {
            val left = index * cellWidth - searchOffset
            clipped(results[index], left, grid.top, left + cellWidth, grid.bottom, grid)?.let(gridCells::add)
        }
    }
    private fun cell(value: String, l: Float, t: Float, r: Float, b: Float, section: String? = null, slot: String = value): EmojiCell {
        val rect = RectF(l, t, r, b)
        return EmojiCell(KeyArea(value, RectF(rect)), rect, section, slot)
    }
    private fun clipped(
        value: String, l: Float, t: Float, r: Float, b: Float, area: RectF, section: String? = null, slot: String = value,
    ) = cell(value, l, t, r, b, section, slot).takeIf { it.key.rect.intersect(area) }

    fun draw(canvas: Canvas, p: Palette, down: KeyArea?, offset: Float, drag: EmojiDrag?) {
        val gradient = keyboardTheme(context)?.gradientEnd(p.background) != null
        if (!gradient) {
            paint.color = p.background
            canvas.drawRect(0f, 0f, width, height, paint)
        }
        canvas.save()
        if (searching && offset > 0f) {
            canvas.clipRect(0f, 0f, width, grid.bottom)
            canvas.translate(0f, offset)
        }
        paint.typeface = typeface
        paint.textSize = fontSize
        drawControls(canvas, p, down)
        if (!searching) {
            if (showPinHint) paint.drawEmojiPinHint(canvas, pinHintBounds, unit, p.muted)
            canvas.save()
            canvas.clipRect(tabStrip)
            for ((key, face) in tabCells) {
                val selected = isSelected(key.value)
                if (key === down) keyFill(canvas, face, p.pressed)
                val section = sections.first { TAB + it.id == key.value }
                icons.draw(canvas, section.icon, face, if (selected) p.text else p.muted, 22 * unit)
            }
            if (tabCells.isNotEmpty()) categoryMarker.draw(canvas, paint, tabStrip, tabOffset, unit, p.muted)
            canvas.restore()
        }
        drawGrid(canvas, p, down, gradient, drag)
        canvas.restore()
    }

    private fun drawControls(canvas: Canvas, p: Palette, down: KeyArea?) {
        for ((key, face) in controls) {
            if (key.value == SEARCH && searching) {
                paint.drawEmojiSearchField(canvas, face, unit, p, icons, query, key === down)
            } else {
                val selected = isSelected(key.value)
                if (selected || key === down) keyFill(canvas, face, if (key === down) p.pressed else p.special)
                val icon = when (key.value) {
                    SEARCH -> R.drawable.ic_search
                    CLOSE -> R.drawable.ic_close
                    SETTINGS -> R.drawable.ic_keyboard_settings
                    FAVORITES_TAB -> R.drawable.ic_emoji_pin
                    RECENT_TAB -> R.drawable.ic_clipboard_clock
                    "⌫" -> R.drawable.ic_backspace
                    else -> R.drawable.ic_emoji_letters
                }
                val size = if (key.value == SEARCH || key.value == CLOSE || key.value == SETTINGS || isTab(key.value)) {
                    ProductTokens.Size.TopBarNavigationIcon.value * context.resources.displayMetrics.density
                } else KeyboardIcons.KEY_SIZE * unit
                icons.draw(canvas, icon, face, if (selected) p.text else p.muted, size)
            }
        }
    }

    private fun drawGrid(canvas: Canvas, p: Palette, down: KeyArea?, gradient: Boolean, drag: EmojiDrag?) {
        val fade = gridOffset < gridLimit && grid.height() > 0
        val layer = if (fade && gradient) canvas.saveLayer(grid, null) else canvas.save()
        canvas.clipRect(grid)
        if (gridCells.isEmpty()) {
            val message = when {
                searching && query.isNotBlank() -> "Эмодзи не найдены"
                searching -> null
                personalTab && recentsOpen -> "Недавних эмодзи пока нет"
                active == FAVORITES -> "Пока нет закреплённых эмодзи"
                else -> null
            }
            if (message != null) {
                paint.textSize = 12 * unit
                label(canvas, message, grid.centerX(), grid.centerY(), p.muted)
            }
        }
        paint.typeface = Typeface.DEFAULT
        paint.textSize = glyphSize
        for (cell in gridCells) {
            val (key, _, section) = cell
            val lifted = drag?.section != null && section == drag.section && key.value == drag.key.value
            if (lifted) continue
            val face = reorderMotion.face(cell)
            if (key === down || isPinned(key.value)) keyFill(canvas, face, if (key === down) p.pressed else p.special)
            label(canvas, key.value, face.centerX(), face.centerY(), p.text)
        }
        if (fade && gradient) paint.fadeEmojiGrid(canvas, grid, unit, Color.WHITE, searching, clearFade)
        canvas.restoreToCount(layer)
        if (fade && !gradient) paint.fadeEmojiGrid(canvas, grid, unit, p.background, searching, null)
    }

    private fun keyFill(canvas: Canvas, face: RectF, color: Int) =
        paint.drawEmojiCap(canvas, face, unit, color)

    private fun label(canvas: Canvas, value: String, x: Float, y: Float, color: Int) =
        paint.drawEmojiLabel(canvas, value, x, y, color, Paint.Align.CENTER)

    fun isTab(value: String) = value.startsWith(TAB)
    fun isSelected(value: String) = if (value == RECENT_TAB) personalTab && recentsOpen else value == TAB + active
    fun description(value: String) = when {
        value == FAVORITES_TAB && showPinHint -> "Закреплённые. $EMOJI_PIN_HINT"
        isTab(value) -> sections.firstOrNull { TAB + it.id == value }?.title ?: value
        value == SEARCH -> if (query.isEmpty()) "Поиск эмодзи" else "Поиск эмодзи, $query"
        value == CLOSE -> if (searching) "Закрыть поиск" else "Закрыть эмодзи"
        value == SETTINGS -> "Настройки эмодзи"
        value == "АБВ" -> "К буквам"
        value == "⌫" -> "Удалить"
        value == "Язык" && searching -> if (searchRussian) "Переключить поиск на английский" else "Переключить поиск на русский"
        else -> value
    }

    fun canPin(value: String) = value in catalog.byText
    fun isPinned(value: String) = value in pins
    fun reorderSection(key: KeyArea): String? {
        val section = gridCells.firstOrNull { it.key === key }?.section ?: return null
        return section.takeIf { id -> sections.any { it.id == id && it.reorderable } }
    }

    fun dropTarget(section: String, source: String, x: Float, y: Float): String? =
        if (grid.contains(x, y)) gridCells.emojiDropTarget(section, x, y) {
            section == FAVORITES || isPinned(source) == isPinned(it)
        } else null

    fun togglePin(value: String) { if (canPin(value)) prefs.togglePin(value) }
    fun record(value: String) { if (showRecents && canPin(value)) prefs.record(value) }

    fun animateReorder(section: String, layout: () -> Unit) = reorderMotion.move(gridCells, section, layout)
    fun cancelReorderMotion() = reorderMotion.cancel()

    fun move(section: String, value: String, target: String) {
        if (section == FAVORITES) prefs.setPins(moveEmojiItem(prefs.pins, value, target))
        else prefs.collections.firstOrNull { it.id == section }?.let { collection ->
            prefs.saveCollection(collection.copy(items = moveEmojiItem(collection.items, value, target)))
        }
    }

    fun select(value: String, russian: Boolean): Boolean = when {
        value == RECENT_TAB -> {
            if (showRecents) {
                val expand = !personalTab || !recentsOpen
                prefs.recentsExpanded = expand
                recentsOpen = expand
                active = FAVORITES
                requestedSection = if (expand) RECENT else FAVORITES
            }
            true
        }
        isTab(value) -> {
            active = value.removePrefix(TAB)
            requestedSection = active
            revealSelectedTab = true
            true
        }
        value == SEARCH -> {
            if (!searching) {
                searching = true
                searchRussian = russian
                searchPage = KeyboardPage.LETTERS
                searchUpper = false
                searchOffset = 0f
            }
            true
        }
        value == CLOSE && searching -> { searching = false; query = ""; results = emptyList(); true }
        else -> false
    }

    fun typeSearch(value: String) {
        when (value) {
            "Язык" -> searchRussian = !searchRussian
            "⇧" -> searchUpper = !searchUpper
            "АБВ" -> searchPage = KeyboardPage.LETTERS
            "Цифры" -> searchPage = KeyboardPage.NUMBER_PAD
            "!?#" -> searchPage = KeyboardPage.SYMBOLS
            "?123" -> searchPage = KeyboardPage.SYMBOLS
            "=\\<" -> searchPage = KeyboardPage.MORE_SYMBOLS
            "⌫" -> query = query.dropLast(1)
            "Пробел" -> if (query.isNotBlank() && !query.endsWith(' ') && query.length < 80) query += ' '
            else -> if (value.length == 1 && !value[0].isISOControl() && value != "↵" && query.length < 80) {
                query += if (searchUpper) value.uppercase() else value
                searchUpper = false
            }
        }
        searchOffset = 0f
    }

    private fun updateResults() {
        results = if (query.isBlank()) sections.firstOrNull { it.id == active }?.items.orEmpty()
            else search.find(query, searchableEmoji)
    }

    fun inTabs(x: Float, y: Float) = !searching && tabStrip.contains(x, y)
    fun inGrid(x: Float, y: Float) = grid.contains(x, y)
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
    fun canScroll(value: String, direction: Int) = when {
        isTab(value) && value != FAVORITES_TAB && value != RECENT_TAB ->
            if (direction > 0) tabOffset < tabLimit else tabOffset > 0
        canPin(value) || isSelected(value) -> if (direction > 0) gridOffset < gridLimit else gridOffset > 0
        else -> false
    }
    fun scroll(value: String, direction: Int) = when {
        isTab(value) && value != FAVORITES_TAB && value != RECENT_TAB ->
            scrollTabs(direction * tabStrip.width() * .75f)
        canPin(value) || isSelected(value) -> scrollGrid(direction * if (searching) grid.width() else grid.height())
        else -> false
    }

    companion object {
        private const val TAB = "emoji-tab:"
        private const val FAVORITES = "favorites"
        private const val RECENT = "recent"
        const val FAVORITES_TAB = TAB + FAVORITES
        private const val RECENT_TAB = TAB + RECENT
        const val SEARCH = "emoji-search"
        const val CLOSE = "emoji-close"
        const val SETTINGS = "emoji-settings"
    }
}
