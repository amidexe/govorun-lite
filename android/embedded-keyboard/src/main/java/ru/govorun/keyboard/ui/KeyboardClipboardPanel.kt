// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.ui.unit.dp
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.product.ui.ProductTokens
import kotlin.math.ceil
import kotlin.math.roundToInt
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
    private val edit: (Card?) -> Unit,
    private val pin: (List<String>) -> Unit,
    private val unpin: (List<KeyboardTemplate>) -> Unit,
    private val removeCards: (List<Card>) -> Unit,
    private val close: () -> Unit,
) {
    data class Card(val text: String, val template: KeyboardTemplate? = null)
    private sealed interface Item {
        data class Section(val label: Int) : Item
        data class Notice(val label: Int) : Item
        data object EnableHistory : Item
        data class Clip(val entry: Card) : Item
    }
    private class ItemHolder(val frame: FrameLayout) : RecyclerView.ViewHolder(frame)
    private data class Action(val icon: Int, val label: Int, val run: () -> Unit)

    private val ui = KeyboardToolViews(context)
    private var palette = ui.palette
    private val inset = ui.px(6.5.dp)
    private val header = ui.row()
    private val headerDivider = View(context)
    private val contents = ui.column()
    private var choosing = false
    private val selected = linkedSetOf<Card>()
    private var menu: FrameLayout? = null
    private var cards = emptyList<Card>()
    private var items = emptyList<Item>()

    private val adapter: RecyclerView.Adapter<ItemHolder> = object : RecyclerView.Adapter<ItemHolder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ItemHolder(FrameLayout(parent.context).apply {
            layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2)
        })

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            val item = items[position]
            val frame = holder.frame
            (frame.layoutParams as StaggeredGridLayoutManager.LayoutParams).isFullSpan = item !is Item.Clip
            val child = when (item) {
                is Item.Section -> labelRow(item.label, section = true)
                is Item.Notice -> labelRow(item.label, section = false)
                Item.EnableHistory -> historyInvitation()
                is Item.Clip -> card(item.entry, interactive = true)
            }
            frame.removeAllViews()
            frame.addView(child, FrameLayout.LayoutParams(-1, -2))
        }
    }
    private val grid = StaggeredGridLayoutManager(2, RecyclerView.VERTICAL)
    private val cardGap = ui.px(9.dp)
    private val list = object : RecyclerView(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
            val minCardWidth = ui.textPx(15f) * 10
            val columns = if (width - cardGap >= minCardWidth * 2) 2 else 1
            if (grid.spanCount != columns) {
                grid.spanCount = columns
                invalidateItemDecorations()
            }
            super.onMeasure(widthSpec, heightSpec)
        }
    }.apply {
        layoutManager = grid
        itemAnimator = null
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(inset, 0, inset, inset)
        clipToPadding = false
        val rowGap = ui.px(8.5.dp)
        addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val params = view.layoutParams as StaggeredGridLayoutManager.LayoutParams
                if (params.isFullSpan) return
                val gap = if (grid.spanCount == 2) cardGap else 0
                val left = params.spanIndex == 0
                outRect.set(if (left) 0 else gap / 2, 0, if (left) gap - gap / 2 else 0, rowGap)
            }
        })
        adapter = this@KeyboardClipboardPanel.adapter
    }
    val view = FrameLayout(context).apply {
        contents.addView(header)
        contents.addView(headerDivider, LinearLayout.LayoutParams(-1, ui.px(1.dp)))
        contents.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(contents, FrameLayout.LayoutParams(-1, -1))
        addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) dismissMenu()
        }
    }

    fun render() {
        val enabled = history.enabled
        val saved = templates()
        val pinnedText = saved.mapTo(hashSetOf(), KeyboardTemplate::text)
        val recent = history.entries().filterNot(pinnedText::contains).map { Card(it) }
        val pinned = saved.map { Card(it.text, it) }
        cards = recent + pinned
        selected.retainAll(cards.toSet())
        if (!enabled && selected.isEmpty()) choosing = false
        items = buildList {
            add(Item.Section(R.string.keyboard_clipboard_recent))
            when {
                !enabled -> add(Item.EnableHistory)
                recent.isEmpty() -> add(Item.Notice(R.string.keyboard_clipboard_empty))
                else -> recent.forEach { add(Item.Clip(it)) }
            }
            add(Item.Section(R.string.keyboard_clipboard_pinned))
            if (pinned.isEmpty()) add(Item.Notice(R.string.keyboard_template_empty))
            else pinned.forEach { add(Item.Clip(it)) }
        }
        renderHeader()
        adapter.notifyDataSetChanged()
    }

    fun updatePalette(value: Palette) {
        if (palette == value) return
        palette = value
        dismissMenu()
        render()
    }

    fun dismiss() {
        dismissMenu()
        cards = emptyList()
        items = emptyList()
        selected.clear()
    }

    fun historyChanged() {
        if (view.isAttachedToWindow) {
            dismissMenu()
            render()
        }
    }

    private fun renderHeader() {
        headerDivider.visibility = if (choosing) View.VISIBLE else View.GONE
        headerDivider.setBackgroundColor(Appearance.mix(palette.background, palette.muted, ProductTokens.Alpha.Divider))
        header.removeAllViews()
        val navigationSize = ProductTokens.Size.TopBarNavigationIcon
        val back = if (choosing) ui.icon(R.drawable.ic_close, android.R.string.cancel, navigationSize, ::stopChoosing)
            else ui.icon(R.drawable.ic_clipboard_back, R.string.keyboard_tools_back, navigationSize, close)
        addHeaderButton(back)
        val title = when {
            !choosing -> label(R.string.keyboard_clipboard)
            selected.isEmpty() -> label(R.string.keyboard_clipboard_choose)
            else -> view.context.getString(R.string.keyboard_clipboard_count, selected.size)
        }
        ui.addFlexible(header, ui.title(title).apply {
            textSize = 17f
            setTextColor(palette.text)
        })
        if (choosing) {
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

    private fun labelRow(labelId: Int, section: Boolean) = ui.text(label(labelId), if (section) 14f else 15f).apply {
        setTextColor(if (section) palette.text else palette.muted)
        includeFontPadding = false
        val horizontal = ui.px(ProductTokens.Spacing.Lg)
        val top = ui.px(if (section) ProductTokens.Spacing.Sm else ProductTokens.Spacing.Xs)
        setPadding(horizontal, top, horizontal, if (section) ui.px(ProductTokens.Spacing.Xs) else ui.gap)
        setAccessibilityHeading(section)
    }

    private fun historyInvitation() = ui.column().apply {
        addView(labelRow(R.string.keyboard_clipboard_history_off, section = true))
        addView(labelRow(R.string.keyboard_clipboard_history_hint, section = false))
        val padding = ui.px(ProductTokens.Spacing.Lg)
        addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = label(R.string.keyboard_clipboard_enable_history)
            textSize = 15f
            typeface = ui.typeface
            setAllCaps(false)
            setTextColor(palette.text)
            setPaddingRelative(padding, 0, padding, 0)
            minimumHeight = ui.touch
            background = ui.ripple(palette.key, ProductTokens.Radius.Sm)
            setOnClickListener { enableHistory() }
        }, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = ui.px(ProductTokens.Spacing.Sm)
            bottomMargin = ui.px(ProductTokens.Spacing.Sm)
        })
    }

    private fun card(entry: Card, interactive: Boolean) = ui.column().apply {
        val selecting = interactive && choosing
        val checked = selecting && entry in selected
        val fill = when {
            checked -> palette.special
            selecting -> Appearance.mix(palette.background, palette.key, .6f)
            else -> palette.key
        }
        background = ui.ripple(fill, ProductTokens.Radius.Md)
        minimumHeight = ui.touch
        val padding = if (interactive) ProductTokens.Spacing.Xxl else 16.dp
        val horizontalPadding = ui.px(padding)
        val verticalPadding = ui.px(padding * 2f)
        setPadding(horizontalPadding, verticalPadding / 2, horizontalPadding, verticalPadding - verticalPadding / 2)
        val main = ui.row().apply { gravity = Gravity.TOP }
        ui.addFlexible(main, ui.text(entry.text, 15f).apply {
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            lineHeight = ui.textPx(21f).roundToInt()
            val font = paint.fontMetricsInt
            val extra = (lineHeight - (font.descent - font.ascent)).coerceAtLeast(0)
            setPadding(0, extra / 2, 0, extra - extra / 2)
            setTextColor(palette.text)
        }, -2)
        if (selecting) {
            val size = ui.px(ProductTokens.Size.TopBarNavigationIcon)
            main.addView(ImageView(view.context).apply {
                setImageResource(if (checked) R.drawable.ic_clipboard_selected else R.drawable.ic_clipboard_select)
                setColorFilter(if (checked) palette.text else palette.muted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(size, size).apply { marginStart = ui.gap })
            isSelected = checked
            stateDescription = if (checked) label(R.string.keyboard_clipboard_selected) else null
        }
        addView(main)
        entry.template?.alias?.takeIf(String::isNotEmpty)?.let { alias ->
            addView(ui.text(alias, 13f).apply {
                setTextColor(palette.muted)
                setPadding(0, ui.gap, 0, 0)
            })
        }
        if (interactive) {
            isFocusable = true
            setOnClickListener {
                if (canUse(entry)) {
                    if (choosing) select(entry) else paste(entry.text)
                }
            }
            setOnLongClickListener {
                if (!canUse(entry)) return@setOnLongClickListener false
                if (choosing) select(entry) else showMenu(this, entry)
                true
            }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    if (!choosing) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_LONG_CLICK, label(R.string.keyboard_clipboard_item_actions)))
                }
            }
        }
    }

    private fun select(entry: Card) {
        if (!selected.add(entry)) selected.remove(entry)
        renderHeader()
        adapter.notifyDataSetChanged()
    }

    private fun canUse(entry: Card) = entry in cards && (entry.template != null || history.enabled)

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

    private fun showMenu(anchor: View, entry: Card) {
        if (!anchor.isAttachedToWindow || !canUse(entry) || view.width <= 0 || view.height <= 0) return
        dismissMenu()
        val actions = buildList<Action> {
            add(Action(R.drawable.ic_keyboard_clipboard, R.string.keyboard_clipboard_insert) { paste(entry.text) })
            if (entry.template == null) {
                add(Action(R.drawable.ic_emoji_pin, R.string.keyboard_clipboard_pin) { pin(listOf(entry.text)) })
            } else if (history.enabled) {
                add(Action(R.drawable.ic_clipboard_unpin, R.string.keyboard_clipboard_unpin) { unpin(listOf(entry.template)) })
            }
            add(Action(R.drawable.ic_clipboard_edit, R.string.keyboard_clipboard_edit) { edit(entry) })
            add(Action(R.drawable.ic_record_trash, R.string.keyboard_clipboard_delete) { removeCards(listOf(entry)) })
        }
        val origin = IntArray(2)
        val location = IntArray(2)
        view.getLocationInWindow(origin)
        anchor.getLocationInWindow(location)
        val menuOnRight = location[0] - origin[0] + anchor.width / 2 < view.width / 2
        val menuInset = ui.inset
        val available = view.width - menuInset - ui.gap - inset
        val textPaint = ui.text("").paint
        val labelWidth = ceil(actions.maxOf { textPaint.measureText(label(it.label)) }).toInt()
        val actionInsets = ui.inset + 2 * ui.gap + ui.px(ProductTokens.Size.TopBarActionIcon + ProductTokens.Spacing.Xxs)
        val desiredWidth = maxOf(ui.px(160.dp), labelWidth + actionInsets)
        val showPreview = desiredWidth <= available / 2
        val menuWidth = minOf(desiredWidth, view.width - 2 * menuInset)
        if (menuWidth <= 0) return
        val stack = ui.column().apply {
            actions.forEachIndexed { index, action ->
                if (index != 0) addView(View(view.context).apply { setBackgroundColor(palette.background) },
                    LinearLayout.LayoutParams(-1, ui.px(1.dp)))
                addView(menuAction(action), LinearLayout.LayoutParams(-1, -2))
            }
        }
        stack.measure(View.MeasureSpec.makeMeasureSpec(menuWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val menuHeight = minOf(stack.measuredHeight, view.height - 2 * inset)
        if (menuHeight <= 0) return
        val y = (view.height - menuHeight) / 2
        val menuLeft = when {
            !showPreview -> (view.width - menuWidth) / 2
            menuOnRight -> view.width - menuInset - menuWidth
            else -> menuInset
        }

        val layout = FrameLayout(view.context).apply {
            setBackgroundColor(Color.argb(96, 0, 0, 0))
            setOnClickListener { dismissMenu() }
        }
        if (showPreview) {
            layout.addView(card(entry, interactive = false), FrameLayout.LayoutParams(available - menuWidth, -2).apply {
                leftMargin = if (menuOnRight) inset else menuLeft + menuWidth + ui.gap
                topMargin = y
            })
        }
        layout.addView(ScrollView(view.context).apply {
            background = Appearance.background(palette.key, ui.px(ProductTokens.Radius.Sm).toFloat())
            clipToOutline = true
            isVerticalScrollBarEnabled = false
            addView(stack)
        }, FrameLayout.LayoutParams(menuWidth, menuHeight).apply {
            leftMargin = menuLeft
            topMargin = y
        })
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
        setOnClickListener { dismissMenu(); action.run() }
    }

    private fun dismissMenu() {
        val layout = menu ?: return
        view.removeView(layout)
        contents.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        menu = null
    }

    private fun label(id: Int) = view.context.getString(id)
}
