// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.compose.ui.unit.dp
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.product.ui.ProductTokens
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
    ) {
        val isCurrent get() = systemClip != null
    }
    private enum class Tab(val title: Int, val icon: Int, val selectedIcon: Int) {
        RECENT(R.string.keyboard_clipboard_recent, R.drawable.ic_emoji_clock, R.drawable.ic_emoji_clock_active),
        TEMPLATES(R.string.keyboard_clipboard_templates_tab, R.drawable.ic_emoji_pin, R.drawable.ic_emoji_pin_active),
    }

    private sealed interface Item {
        data object Invitation : Item
        data class Notice(val label: Int) : Item
        data class Clip(
            val entry: Card, val choosing: Boolean, val selected: Boolean,
            val editable: Boolean = true, val wide: Boolean = entry.isCurrent,
        ) : Item
    }
    private class ItemHolder(view: View) : RecyclerView.ViewHolder(view)
    private data class Action(val icon: Int, val label: Int, val run: () -> Unit)
    private data class ScrollPosition(
        val entry: Card?, val index: Int, val offset: Int,
        val itemCount: Int, val layout: Parcelable?,
    )

    private val ui = KeyboardToolViews(context)
    private var palette = ui.palette
    private val inset = ui.px(ProductTokens.Spacing.Sm)
    private val header = ui.row()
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
    private var listeningForClip = false
    // Keep the grid still when pasting with the panel open. A new panel starts afresh.
    private var displayedClipTime: Long? = null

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
        }.apply { layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2) })

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            val item = getItem(position)
            // A recycled clip can be the wide system preview or a regular history entry.
            val params = holder.itemView.layoutParams as StaggeredGridLayoutManager.LayoutParams
            params.isFullSpan = item !is Item.Clip || item.wide
            when (item) {
                Item.Invitation -> (holder.itemView as FrameLayout).apply {
                    removeAllViews()
                    addView(ui.clipboardInvitation(enableHistory), FrameLayout.LayoutParams(-1, -2))
                }
                is Item.Clip -> (holder.itemView as KeyboardClipboardCard).bind(
                    item.entry, font.sp, palette, item.choosing, item.selected, item.editable, item.wide,
                )
                is Item.Notice -> (holder.itemView as TextView).apply {
                    text = label(item.label)
                    setTextColor(palette.muted)
                }
            }
        }
    }
    private val grid = StaggeredGridLayoutManager(2, RecyclerView.VERTICAL).apply {
        // Keep the chosen columns when a drag settles.
        gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_NONE
    }
    private val cardGap = ui.px(ProductTokens.Spacing.Sm)
    private val list = object : RecyclerView(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
            val minCardWidth = ui.textPx(font.sp) * 11f + ui.gap
            val columns = if (width - cardGap >= minCardWidth * 2) 2 else 1
            if (grid.spanCount != columns) {
                grid.spanCount = columns
                positions.clear()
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
                val params = view.layoutParams as StaggeredGridLayoutManager.LayoutParams
                if (params.isFullSpan || grid.spanCount == 1) {
                    outRect.set(0, 0, 0, cardGap)
                    return
                }
                // In a vertical staggered grid span 0 is physically left, even in RTL.
                val left = params.spanIndex == 0
                outRect.set(if (left) 0 else cardGap / 2, 0, if (left) cardGap - cardGap / 2 else 0, cardGap)
            }
        })
        adapter = this@KeyboardClipboardPanel.adapter
    }
    val view = FrameLayout(context).apply {
        contents.addView(header)
        contents.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(contents, FrameLayout.LayoutParams(-1, -1))
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                listenForClip(history.enabled)
            }

            override fun onViewDetachedFromWindow(view: View) {
                listenForClip(false)
            }
        })
        addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (menu !is KeyboardClipboardDetail && (r - l != oldR - oldL || b - t != oldB - oldT)) dismissMenu()
        }
    }

    fun render(restoreTab: Boolean = false) {
        val enabled = history.enabled
        listenForClip(enabled && view.isAttachedToWindow)
        val saved = templates()
        val pinnedText = saved.mapTo(hashSetOf(), KeyboardTemplate::text)
        cards = if (tab == Tab.RECENT) history.entries().filterNot(pinnedText::contains).map { Card(it) }
            else saved.map { Card(it.text, it) }
        selected.retainAll(cards.toSet())
        if (cards.isEmpty()) choosing = false
        if (openEntry?.let { !canUse(it) } == true) dismissMenu()
        val current = if (enabled && tab == Tab.RECENT && !choosing) readCurrent()?.takeIf { clip ->
            // A system preview decorates a recent entry. Never recreate a removed,
            // edited or pinned card from the still unchanged Android clipboard.
            // Oversized copies are deliberately not persisted and remain paste-only.
            val stored = cards.any { it.text == clip.text }
            (stored || clip.text.length > MAX_CLIPBOARD_TEXT && clip.text !in pinnedText) &&
                (!clip.used || clip.timestamp == displayedClipTime || !stored)
        } else null
        if (tab == Tab.RECENT && !choosing) displayedClipTime = current?.timestamp
        val showInvitation = tab == Tab.RECENT && !enabled
        // In selection mode use the stored entry (never paste the system clip), but
        // keep its preview size if it is still the first item.
        val firstPreview = (adapter.currentList.firstOrNull() as? Item.Clip)?.takeIf { choosing && it.wide }
        val items = buildList {
            if (current != null) {
                val entry = Card(current.text, systemClip = current)
                add(Item.Clip(entry, false, false, editable = canUse(entry)))
            }
            for (card in cards) if (card.text != current?.text) {
                val wide = isEmpty() && firstPreview != null && sameCard(firstPreview.entry, card)
                add(Item.Clip(card, choosing, card in selected, wide = wide))
            }
            if (showInvitation) add(Item.Invitation)
            else if (isEmpty()) add(Item.Notice(
                if (tab == Tab.RECENT) R.string.keyboard_clipboard_empty else R.string.keyboard_template_empty,
            ))
        }
        val atTop = list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !list.canScrollVertically(-1)
        val renderedTab = tab
        val fontChanged = font != history.font
        font = history.font
        if (fontChanged) {
            positions.clear()
            grid.invalidateSpanAssignments()
        }
        // A removed full-span first row leaves both spans with the old anchor, even
        // if just one short card remains. Rebuild that boundary in one UI turn.
        val lostWideRow = (adapter.currentList.firstOrNull() as? Item.Clip)?.wide == true &&
            (items.firstOrNull() as? Item.Clip)?.wide != true
        if (lostWideRow || showInvitation && adapter.currentList.any { it is Item.Clip }) {
            adapter.submitList(null)
            grid.invalidateSpanAssignments()
        }
        val layoutChanged = adapter.currentList != items
        adapter.submitList(items) {
            if (renderedTab == tab) {
                // A recycled card can move to the opposite column after a full-width item.
                if (layoutChanged) list.invalidateItemDecorations()
                if (showInvitation || !restoreTab && atTop) grid.scrollToPositionWithOffset(0, 0)
                else if (restoreTab) restorePosition()
            }
        }
        if (fontChanged) adapter.notifyItemRangeChanged(0, adapter.itemCount)
        renderHeader()
    }

    private fun switchTab(target: Tab) {
        if (target == tab) return
        val index = grid.findFirstVisibleItemPositions(null).filter { it >= 0 }.minOrNull() ?: RecyclerView.NO_POSITION
        val anchor = grid.findViewByPosition(index)
        if (index >= 0 && anchor != null) {
            val entry = (adapter.currentList.getOrNull(index) as? Item.Clip)?.entry
            positions[tab] = ScrollPosition(
                entry, index, grid.getDecoratedTop(anchor) - list.paddingTop,
                adapter.itemCount, grid.onSaveInstanceState(),
            )
        }
        list.stopScroll()
        tab = target
        selected.clear()
        choosing = false
        dismissMenu()
        render(restoreTab = true)
    }

    private fun restorePosition() {
        val saved = positions.remove(tab)
        val entry = saved?.entry
        val match = if (entry == null) -1 else adapter.currentList.indexOfFirst {
            it is Item.Clip && sameCard(entry, it.entry)
        }
        // Restore both column offsets together when returning to the same history.
        if (saved?.layout != null && saved.index == match && saved.itemCount == adapter.itemCount) {
            grid.onRestoreInstanceState(saved.layout)
            return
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

    private fun listenForClip(enabled: Boolean) {
        val system = clipboard ?: return
        if (enabled == listeningForClip) return
        listeningForClip = enabled
        if (enabled) system.addPrimaryClipChangedListener(clipboardListener)
        else system.removePrimaryClipChangedListener(clipboardListener)
    }

    private fun renderHeader() {
        header.removeAllViews()
        if (choosing) {
            val title = if (selected.isEmpty()) label(R.string.keyboard_clipboard_choose)
                else view.context.getString(R.string.keyboard_clipboard_count, selected.size)
            ui.addFlexible(header, ui.title(title).apply { setPaddingRelative(ui.inset, 0, 0, 0) })
            addHeaderButton(R.drawable.ic_record_trash, R.string.keyboard_clipboard_delete,
                enabled = selected.isNotEmpty()) { takeSelection(removeCards) }
            val onlyPinned = selected.isNotEmpty() && selected.all { it.template != null }
            val icon = if (onlyPinned) R.drawable.ic_clipboard_unpin else R.drawable.ic_emoji_pin
            val text = if (onlyPinned) R.string.keyboard_clipboard_unpin else R.string.keyboard_clipboard_pin
            addHeaderButton(icon, text, enabled = selected.isNotEmpty() && (!onlyPinned || history.enabled)) {
                takeSelection(::pinOrUnpin)
            }
            addHeaderButton(R.drawable.ic_keyboard_add, R.string.keyboard_template_new,
                enabled = selected.isEmpty()) { edit(null) }
            addHeaderButton(R.drawable.ic_close, android.R.string.cancel, click = ::stopChoosing)
        } else {
            for (section in Tab.entries) {
                val active = section == tab
                addHeaderButton(if (active) section.selectedIcon else section.icon, section.title, section = section) {
                    switchTab(section)
                }
            }
            ui.addFlexible(header, Space(header.context))
            addHeaderButton(R.drawable.ic_keyboard_add, R.string.keyboard_template_new) { edit(null) }
            addHeaderButton(R.drawable.ic_clipboard_selected, R.string.keyboard_clipboard_choose,
                enabled = cards.isNotEmpty()) {
                choosing = true
                render()
            }
            addHeaderButton(R.drawable.ic_close, R.string.keyboard_tools_back, click = close)
        }
    }

    private fun addHeaderButton(
        icon: Int, description: Int, enabled: Boolean = true, section: Tab? = null, click: () -> Unit,
    ) {
        ui.addIcon(header, ui.icon(icon, description, KeyboardOverlayStyle.PANEL_ICON_DP.dp, click).apply {
            isSelected = section == tab
            tooltipText = contentDescription
            KeyboardIcons.tintHeaderButton(this, if (section == null || isSelected) palette.text else palette.muted)
            isEnabled = enabled
            alpha = if (enabled) 1f else .38f
        })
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
            if (history.enabled && !pasteCurrent(current)) render()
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
        val cell = Rect(0, 0, anchor.width, anchor.height)
        cell.offset(location[0] - origin[0], location[1] - origin[1])
        val layout = ui.contextMenu(view, cell, actions.map(::menuAction), ::dismissMenu) ?: return
        openEntry = entry
        contents.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.addView(layout, FrameLayout.LayoutParams(-1, -1))
        menu = layout
        layout.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    private fun menuAction(action: Action) = ui.menuItem(action.icon, label(action.label)) {
        val entry = openEntry
        dismissMenu()
        if (entry != null && canUse(entry)) action.run()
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
