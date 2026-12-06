// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.unit.dp
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.product.ui.ProductTokens
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardIcons
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

internal class KeyboardClipboardPanel(
    context: Context,
    private val history: KeyboardClipboard,
    private val templates: () -> List<KeyboardTemplate>,
    private val enableHistory: () -> Unit,
    private val paste: (String) -> Unit,
    private val readCurrent: () -> KeyboardQuickPaste.CurrentClip?,
    private val pasteCurrent: (KeyboardQuickPaste.CurrentClip) -> Boolean,
    private val edit: (Card?) -> Unit,
    private val pin: (List<String>) -> Unit,
    private val unpin: (List<KeyboardTemplate>) -> Unit,
    private val removeCards: (List<Card>) -> Unit,
    private val close: () -> Unit,
) {
    data class Card(
        val text: String,
        val template: KeyboardTemplate? = null,
        val systemClip: KeyboardQuickPaste.CurrentClip? = null,
    )
    private enum class Tab(val title: Int) {
        RECENT(R.string.keyboard_clipboard_recent),
        TEMPLATES(R.string.keyboard_clipboard_templates_tab),
    }

    private sealed interface Item {
        data object Invitation : Item
        data class Notice(val label: Int) : Item
        data class Clip(val entry: Card, val choosing: Boolean, val selected: Boolean, val editable: Boolean = true) : Item
    }
    private class ItemHolder(view: View) : RecyclerView.ViewHolder(view)
    private data class Action(val icon: Int, val label: Int, val run: () -> Unit)
    private data class ScrollPosition(val entry: Card?, val index: Int, val offset: Int)

    private val ui = KeyboardToolViews(context)
    private var palette = ui.palette
    private val inset = ui.px(ProductTokens.Spacing.Sm)
    private val header = ui.row()
    private val headerDivider = View(context)
    private val contents = ui.column()
    private var tab = Tab.RECENT
    private val positions = mutableMapOf<Tab, ScrollPosition>()
    private var choosing = false
    private val selected = linkedSetOf<Card>()
    private var menu: View? = null
    private var openEntry: Card? = null
    private var cards = emptyList<Card>()
    private var font = history.font
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener(::historyChanged)

    private val adapter = object : ListAdapter<Item, ItemHolder>(object : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(old: Item, new: Item) = when {
            old is Item.Clip && new is Item.Clip -> sameCard(old.entry, new.entry)
            else -> old == new
        }

        override fun areContentsTheSame(old: Item, new: Item) = old == new
    }) {
        override fun getItemViewType(position: Int) = when (getItem(position)) {
            Item.Invitation -> INVITATION
            is Item.Clip -> CARD
            is Item.Notice -> NOTICE
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = ItemHolder(when (type) {
            CARD -> KeyboardClipboardCard(ui, ::activate, ::hold, ::showMenu)
            INVITATION -> FrameLayout(parent.context)
            else -> labelRow(R.string.keyboard_clipboard_empty)
        }.apply { layoutParams = GridLayoutManager.LayoutParams(-1, -2) })

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            when (val item = getItem(position)) {
                Item.Invitation -> (holder.itemView as FrameLayout).apply {
                    removeAllViews()
                    addView(ui.clipboardInvitation(enableHistory), FrameLayout.LayoutParams(-1, -2))
                }
                is Item.Clip -> (holder.itemView as KeyboardClipboardCard).bind(
                    item.entry, font.sp, palette, item.choosing, item.selected, item.editable,
                )
                is Item.Notice -> (holder.itemView as TextView).apply {
                    text = label(item.label)
                    setTextColor(palette.muted)
                }
            }
        }
    }
    private val grid = GridLayoutManager(context, 2).apply {
        spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) =
                if (adapter.currentList.getOrNull(position) is Item.Clip) 1 else spanCount
        }
    }
    private val cardGap = ui.px(ProductTokens.Spacing.Sm)
    private val list = object : RecyclerView(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
            val minCardWidth = ui.textPx(font.sp) * 11f + ui.gap
            val columns = if (width - cardGap >= minCardWidth * 2) 2 else 1
            if (grid.spanCount != columns) {
                grid.spanCount = columns
                invalidateItemDecorations()
            }
            super.onMeasure(widthSpec, heightSpec)
        }
    }.apply {
        layoutManager = grid
        setHasFixedSize(true)
        itemAnimator = null
        isVerticalScrollBarEnabled = true
        scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        setPaddingRelative(inset, cardGap, inset, inset)
        clipToPadding = false
        addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val params = view.layoutParams as GridLayoutManager.LayoutParams
                if (params.spanSize != 1 || grid.spanCount == 1) {
                    outRect.set(0, 0, 0, cardGap)
                    return
                }
                val start = params.spanIndex == 0
                val left = start != (parent.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                outRect.set(if (left) 0 else cardGap / 2, 0, if (left) cardGap - cardGap / 2 else 0, cardGap)
            }
        })
        adapter = this@KeyboardClipboardPanel.adapter
    }
    val view = FrameLayout(context).apply {
        contents.addView(header)
        contents.addView(headerDivider, LinearLayout.LayoutParams(-1, ui.px(1.dp)))
        contents.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(contents, FrameLayout.LayoutParams(-1, -1))
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                clipboard?.addPrimaryClipChangedListener(clipboardListener)
            }

            override fun onViewDetachedFromWindow(view: View) {
                clipboard?.removePrimaryClipChangedListener(clipboardListener)
            }
        })
        addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (menu !is KeyboardClipboardDetail && (r - l != oldR - oldL || b - t != oldB - oldT)) dismissMenu()
        }
    }

    fun render(restoreTab: Boolean = false) {
        val enabled = history.enabled
        val saved = templates()
        val pinnedText = saved.mapTo(hashSetOf(), KeyboardTemplate::text)
        cards = if (tab == Tab.RECENT) history.entries().filterNot(pinnedText::contains).map { Card(it) }
            else saved.map { Card(it.text, it) }
        selected.retainAll(cards.toSet())
        if (cards.isEmpty()) choosing = false
        if (openEntry?.let { !canUse(it) } == true) dismissMenu()
        val current = if (tab == Tab.RECENT && !choosing) readCurrent()?.takeIf { clip ->
            !clip.used || (clip.text !in pinnedText && cards.none { it.text == clip.text })
        } else null
        val showInvitation = tab == Tab.RECENT && !enabled
        val items = buildList {
            if (current != null) {
                val entry = Card(current.text, systemClip = current)
                add(Item.Clip(entry, false, false, editable = canUse(entry)))
            }
            for (card in cards) if (card.text != current?.text) add(Item.Clip(card, choosing, card in selected))
            if (showInvitation) add(Item.Invitation)
            else if (isEmpty()) add(Item.Notice(
                if (tab == Tab.RECENT) R.string.keyboard_clipboard_empty else R.string.keyboard_template_empty,
            ))
        }
        val atTop = list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !list.canScrollVertically(-1)
        val renderedTab = tab
        val fontChanged = font != history.font
        font = history.font
        if (fontChanged) list.requestLayout()
        adapter.submitList(items) {
            if (renderedTab == tab) {
                if (restoreTab) restorePosition() else if (atTop) grid.scrollToPositionWithOffset(0, 0)
            }
        }
        if (fontChanged) adapter.notifyItemRangeChanged(0, adapter.itemCount)
        renderHeader()
    }

    private fun switchTab(target: Tab) {
        if (target == tab) return
        val index = grid.findFirstVisibleItemPosition()
        val anchor = grid.findViewByPosition(index)
        if (index >= 0 && anchor != null) {
            val entry = (adapter.currentList.getOrNull(index) as? Item.Clip)?.entry
            positions[tab] = ScrollPosition(entry, index, grid.getDecoratedTop(anchor) - list.paddingTop)
        }
        list.stopScroll()
        tab = target
        selected.clear()
        choosing = false
        dismissMenu()
        render(restoreTab = true)
    }

    private fun restorePosition() {
        val saved = positions[tab]
        val entry = saved?.entry
        val match = if (entry == null) -1 else adapter.currentList.indexOfFirst {
            it is Item.Clip && sameCard(entry, it.entry)
        }
        val index = if (match >= 0) match else minOf(saved?.index ?: 0, (adapter.itemCount - 1).coerceAtLeast(0))
        grid.scrollToPositionWithOffset(index, saved?.offset ?: 0)
    }

    fun updatePalette(value: Palette) {
        if (palette == value) return
        palette = value
        dismissMenu()
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
        render()
    }

    fun dismiss() {
        dismissMenu()
        cards = emptyList()
        adapter.submitList(emptyList())
        selected.clear()
    }

    fun historyChanged() {
        if (view.isAttachedToWindow) {
            render()
        }
    }

    private fun renderHeader() {
        headerDivider.setBackgroundColor(Appearance.mix(palette.background, palette.muted, ProductTokens.Alpha.Divider))
        header.removeAllViews()
        val navigationSize = ProductTokens.Size.TopBarNavigationIcon
        val back = if (choosing) ui.icon(R.drawable.ic_close, android.R.string.cancel, navigationSize, ::stopChoosing)
            else ui.icon(R.drawable.ic_clipboard_back, R.string.keyboard_tools_back, navigationSize, close)
        addHeaderButton(back)
        if (choosing) {
            val title = if (selected.isEmpty()) label(R.string.keyboard_clipboard_choose)
                else view.context.getString(R.string.keyboard_clipboard_count, selected.size)
            ui.addFlexible(header, ui.title(title))
            addHeaderButton(ui.icon(R.drawable.ic_record_trash, R.string.keyboard_clipboard_delete) {
                takeSelection(removeCards)
            }, enabled = selected.isNotEmpty())
            val onlyPinned = selected.isNotEmpty() && selected.all { it.template != null }
            val icon = if (onlyPinned) R.drawable.ic_clipboard_unpin else R.drawable.ic_emoji_pin
            val text = if (onlyPinned) R.string.keyboard_clipboard_unpin else R.string.keyboard_clipboard_pin
            addHeaderButton(ui.icon(icon, text) { takeSelection(::pinOrUnpin) },
                enabled = selected.isNotEmpty() && (!onlyPinned || history.enabled))
            addHeaderButton(ui.icon(R.drawable.ic_keyboard_add, R.string.keyboard_template_new) { edit(null) },
                enabled = selected.isEmpty())
        } else {
            for (section in Tab.entries) {
                val icon = if (section == Tab.RECENT) R.drawable.ic_clipboard_clock else R.drawable.ic_clipboard_bookmark
                val button = ui.clipboardAction(icon, section.title, section == tab) { switchTab(section) }
                header.addView(button, LinearLayout.LayoutParams(0, ui.touch, 1f))
            }
            addHeaderButton(ui.icon(R.drawable.ic_keyboard_add, R.string.keyboard_template_new) { edit(null) })
            addHeaderButton(ui.icon(R.drawable.ic_clipboard_selected, R.string.keyboard_clipboard_choose) {
                choosing = true
                render()
            }, enabled = cards.isNotEmpty())
        }
    }

    private fun addHeaderButton(button: ImageButton, enabled: Boolean = true) {
        KeyboardIcons.tintHeaderButton(button, palette.muted)
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else .38f
        ui.addIcon(header, button)
    }

    private fun labelRow(labelId: Int) = ui.text(label(labelId), 15f).apply {
        setTextColor(palette.muted)
        includeFontPadding = false
        val horizontal = ui.px(ProductTokens.Spacing.Lg)
        setPaddingRelative(horizontal, ui.px(ProductTokens.Spacing.Sm), horizontal, ui.gap)
    }

    private fun activate(entry: Card) {
        val current = entry.systemClip
        if (current != null) {
            if (!pasteCurrent(current)) render()
            return
        }
        if (!canUse(entry)) return
        if (choosing) select(entry) else paste(entry.text)
    }

    private fun hold(entry: Card): Boolean {
        if (!canUse(entry)) return false
        if (choosing) select(entry) else showDetail(entry)
        return true
    }

    private fun select(entry: Card) {
        if (!selected.add(entry)) selected.remove(entry)
        render()
    }

    private fun canUse(entry: Card) =
        (entry.template != null || history.enabled) && cards.any { sameCard(it, entry) }

    private fun stopChoosing() {
        choosing = false
        selected.clear()
        render()
    }

    private fun takeSelection(action: (List<Card>) -> Unit) {
        val items = selected.filter(::canUse)
        if (items.isEmpty()) return
        stopChoosing()
        action(items)
    }

    private fun pinOrUnpin(items: List<Card>) {
        val recent = items.filter { it.template == null }.map(Card::text)
        if (recent.isNotEmpty()) pin(recent) else if (history.enabled) unpin(items.mapNotNull(Card::template))
    }

    private fun actionsFor(entry: Card) = buildList {
        add(Action(R.drawable.ic_keyboard_clipboard, R.string.keyboard_clipboard_insert) { paste(entry.text) })
        if (entry.template == null) {
            add(Action(R.drawable.ic_clipboard_bookmark, R.string.keyboard_template_save) { pin(listOf(entry.text)) })
        } else if (history.enabled) {
            add(Action(R.drawable.ic_clipboard_unpin, R.string.keyboard_clipboard_unpin) { unpin(listOf(entry.template)) })
        }
        add(Action(R.drawable.ic_clipboard_edit, R.string.keyboard_clipboard_edit) { edit(entry) })
        add(Action(R.drawable.ic_record_trash, R.string.keyboard_clipboard_delete) { removeCards(listOf(entry)) })
    }

    private fun showDetail(entry: Card) {
        if (!canUse(entry)) return
        dismissMenu()
        val detail = KeyboardClipboardDetail(ui, entry.text, font.sp, ::dismissMenu)
        for (action in actionsFor(entry)) {
            detail.addAction(action.icon, action.label, action.label == R.string.keyboard_clipboard_insert ||
                action.label == R.string.keyboard_template_save) {
                dismissMenu()
                if (canUse(entry)) action.run()
            }
        }
        openEntry = entry
        contents.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.addView(detail, FrameLayout.LayoutParams(-1, -1))
        menu = detail
        detail.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    private fun showMenu(anchor: View, entry: Card) {
        if (!anchor.isAttachedToWindow || !canUse(entry) || view.width <= 0 || view.height <= 0) return
        dismissMenu()
        val actions = listOf(Action(R.drawable.ic_clipboard_expand, R.string.keyboard_clipboard_expand) { showDetail(entry) }) + actionsFor(entry)
        val origin = IntArray(2)
        val location = IntArray(2)
        view.getLocationInWindow(origin)
        anchor.getLocationInWindow(location)
        val width = minOf(ui.px(196.dp), view.width - 2 * inset)
        if (width <= 0) return
        val stack = ui.column().apply {
            for (action in actions) addView(menuAction(action), LinearLayout.LayoutParams(-1, -2))
        }
        stack.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val height = minOf(stack.measuredHeight, view.height - 2 * inset)
        if (height <= 0) return
        val layout = FrameLayout(ui.context).apply { setOnClickListener { dismissMenu() } }
        layout.addView(ScrollView(ui.context).apply {
            background = Appearance.background(palette.key, ui.px(ProductTokens.Radius.Md).toFloat())
            elevation = ui.px(4.dp).toFloat()
            clipToOutline = true
            addView(stack)
        }, FrameLayout.LayoutParams(width, height).apply {
            leftMargin = (location[0] - origin[0]).coerceIn(inset, view.width - width - inset)
            topMargin = (location[1] - origin[1]).coerceIn(inset, view.height - height - inset)
        })
        openEntry = entry
        contents.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.addView(layout, FrameLayout.LayoutParams(-1, -1))
        menu = layout
        layout.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    private fun menuAction(action: Action) = ui.row().apply {
        minimumHeight = ui.touch
        setPaddingRelative(ui.inset, ui.gap, ui.gap, ui.gap)
        background = ui.ripple(Color.TRANSPARENT, ProductTokens.Radius.Xs)
        val iconSize = ui.px(ProductTokens.Size.TopBarActionIcon)
        addView(ImageView(view.context).apply {
            setImageResource(action.icon)
            setColorFilter(palette.muted)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = ui.gap })
        addView(ui.text(label(action.label), 15f).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.text)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        isFocusable = true
        contentDescription = label(action.label)
        setOnClickListener {
            val entry = openEntry
            dismissMenu()
            if (entry != null && canUse(entry)) action.run()
        }
    }

    private fun dismissMenu() {
        val layout = menu ?: return
        view.removeView(layout)
        contents.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        menu = null
        openEntry = null
    }

    private fun label(id: Int) = ui.context.getString(id)

    private companion object {
        const val CARD = 0
        const val NOTICE = 1
        const val INVITATION = 2

        fun sameCard(first: Card, second: Card): Boolean {
            val id = first.template?.id
            return if (id == null) second.template == null && first.text == second.text
            else id == second.template?.id
        }
    }

}
