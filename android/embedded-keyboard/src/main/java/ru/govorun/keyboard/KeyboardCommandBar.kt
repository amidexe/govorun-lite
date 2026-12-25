// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.KeyboardEditIcon
import ru.govorun.keyboard.editor.keyboardTextEditIcon
import ru.govorun.keyboard.ui.HEADER_SCROLL_FADE_DP
import ru.govorun.keyboard.ui.KeyboardCommandStrip
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.KeyboardQuickPasteButton
import ru.govorun.keyboard.ui.KeyboardStyleShortcut
import ru.govorun.keyboard.ui.KeyboardToolbarItem

enum class KeyboardEditState { UNAVAILABLE, READY, WORKING, UNDO, REDO }

class KeyboardToolActions internal constructor(
    internal val editState: () -> KeyboardEditState = { KeyboardEditState.UNAVAILABLE },
    internal val clipboardAvailable: () -> Boolean = { false },
    internal val clipboard: () -> Unit = {},
    internal val pasteTimestamp: () -> Long? = { null },
    internal val paste: (Long) -> Unit = {},
    internal val acceptSwipe: () -> Unit = {},
    internal val moveCursor: (String) -> Unit = {},
    internal val splitState: () -> Boolean? = { null },
    internal val toggleSplit: () -> Unit = {},
    internal val keysFloating: () -> Boolean = { false },
    internal val toggleFloatingKeys: () -> Unit = {},
    internal val canOpenEmoji: () -> Boolean = { false },
    internal val openEmoji: () -> Unit = {},
    internal val canSelectAll: () -> Boolean = { false },
    internal val selectAll: () -> Unit = {},
    internal val canCopySelection: () -> Boolean = { false },
    internal val copySelection: () -> Unit = {},
    internal val cutSelection: () -> Unit = {},
    internal val canAddDictationTerm: () -> Boolean = { false },
    internal val addDictationTerm: () -> Unit = {},
    internal val defaultEditAvailable: () -> Boolean = { false },
    internal val selfHostedEdits: () -> Boolean = { false },
    internal val shortcuts: () -> List<KeyboardStyleShortcut> = { emptyList() },
    internal val selection: () -> Pair<Int, Int>? = { null },
    internal val contextualRange: () -> Pair<Int, Int>? = { null },
    internal val shortEditMinimum: () -> Int? = { null },
    internal val editorRange: () -> Pair<Int, Int>? = { null },
    internal val previewStyle: (Pair<Int, Int>, Boolean) -> KeyboardStylePreview? = { _, _ -> null },
    internal val applyEdit: (String, Pair<Int, Int>?) -> Unit = { _, _ -> },
    internal val toggleEdit: () -> Unit = {},
    internal val dictationStyling: () -> Boolean? = { null },
    internal val displayedDictationStyling: () -> Boolean? = dictationStyling,
    internal val dictationStyleBlock: () -> String? = { null },
    internal val toggleDictationStyling: () -> Boolean = { false },
    internal val dictationStyleName: () -> String? = { null },
)

internal enum class KeyboardCommand(val label: Int, val icon: Int) {
    IMPROVE(R.string.keyboard_improve, com.product.ui.R.drawable.ic_keyboard_text_official),
    CLIPBOARD(R.string.keyboard_clipboard, R.drawable.ic_keyboard_clipboard),
    EMOJI(R.string.keyboard_command_emoji, R.drawable.ic_keyboard_smiley),
    SPLIT(R.string.keyboard_split, R.drawable.ic_keyboard_split),
    COMPACT(R.string.keyboard_compact_panel, R.drawable.ic_keyboard),
    SETTINGS(R.string.keyboard_command_settings, R.drawable.ic_keyboard_settings),
    FLOAT_KEYS(R.string.keyboard_float_keys, R.drawable.ic_keyboard_float),
    DICTATION_DICTIONARY(R.string.keyboard_add_dictation_term, R.drawable.ic_keyboard_dictionary_add),
    SELECT_ALL(R.string.keyboard_select_all, R.drawable.ic_keyboard_select_all),
    COPY(R.string.keyboard_copy_selection, R.drawable.ic_keyboard_copy),
    PASTE(R.string.keyboard_clipboard_insert, R.drawable.ic_keyboard_quick_paste),
    CUT(R.string.keyboard_cut_selection, R.drawable.ic_keyboard_cut),
    LEFT(R.string.keyboard_command_left, R.drawable.ic_keyboard_arrow_left),
    RIGHT(R.string.keyboard_command_right, R.drawable.ic_keyboard_arrow_right);

    companion object {
        const val ORDER = "keyboard_command_order"

    }
}

internal class KeyboardCommandBar(
    context: Context,
    private val actions: KeyboardToolActions,
    settings: () -> Unit,
    toggleMode: () -> Unit,
    openModes: (View) -> Boolean,
    openEditStyles: (View, Boolean) -> Unit,
    private val onModeChanged: () -> Unit,
) : FrameLayout(context) {
    internal var mode: KeyboardCommandMode = KeyboardCommandMode.Editing
        private set
    val manuallyOpen get() = mode == KeyboardCommandMode.Manual
    var waitingForWords = false
    private var palette = Appearance.palette(context)
    private val dp = resources.displayMetrics.density

    internal val caretMoves = ToolbarCaretMoves()
    private val cursorRepeat = ToolbarCursorRepeat(::stepCursor, caretMoves)
    private val commandRow = object : LinearLayout(context) {
        init { gravity = Gravity.CENTER }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val handled = super.dispatchTouchEvent(event)
            if (handled && event.actionMasked == MotionEvent.ACTION_DOWN) performKeyboardHaptic()
            return handled
        }
    }
    private val commandStrip = KeyboardCommandStrip(context).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength((HEADER_SCROLL_FADE_DP * dp).roundToInt())
        overScrollMode = OVER_SCROLL_NEVER
        addView(commandRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }
    private val improve = KeyboardEditIcon(context) {}
    private val improveButton = improve.view.apply {
        setOnClickListener { openEditStyles(it, false) }
        improve.onHold { openEditStyles(it, true) }
    }
    private val pasteButton = KeyboardQuickPasteButton(context, actions.paste)
    private val clipboardButton = KeyboardIcons.headerButton(context, KeyboardCommand.CLIPBOARD.icon,
        context.getString(R.string.keyboard_clipboard), actions.clipboard)
    private val emojiButton = KeyboardIcons.headerButton(context, KeyboardCommand.EMOJI.icon,
        context.getString(KeyboardCommand.EMOJI.label), actions.openEmoji).apply { tooltipText = contentDescription }
    private val selectAllButton = KeyboardIcons.headerButton(context, KeyboardCommand.SELECT_ALL.icon,
        context.getString(R.string.keyboard_select_all), actions.selectAll).apply { tooltipText = contentDescription }
    private val cutButton = KeyboardIcons.headerButton(context, KeyboardCommand.CUT.icon,
        context.getString(R.string.keyboard_cut_selection), actions.cutSelection).apply { tooltipText = contentDescription }
    private val copyButton = KeyboardIcons.headerButton(context, KeyboardCommand.COPY.icon,
        context.getString(R.string.keyboard_copy_selection), actions.copySelection).apply { tooltipText = contentDescription }
    private var renderedSplit: Boolean? = null
    private val splitButton by lazy {
        KeyboardIcons.headerButton(context, KeyboardCommand.SPLIT.icon,
            context.getString(R.string.keyboard_split), actions.toggleSplit)
    }
    private var renderedFloating = false
    private val floatingButton = KeyboardIcons.headerButton(context, KeyboardCommand.FLOAT_KEYS.icon,
        context.getString(R.string.keyboard_float_keys), actions.toggleFloatingKeys).apply { tooltipText = contentDescription }
    private val collapseButton = KeyboardIcons.headerButton(context, KeyboardCommand.COMPACT.icon,
        context.getString(R.string.keyboard_fold_action)) {}.apply {
        setOnClickListener { toggleMode() }
        setOnLongClickListener(openModes)
    }
    private val settingsButton = KeyboardIcons.headerButton(context, KeyboardCommand.SETTINGS.icon,
        context.getString(R.string.keyboard_command_settings), settings)
    private val dictionaryButton = KeyboardIcons.headerButton(context, KeyboardCommand.DICTATION_DICTIONARY.icon,
        context.getString(R.string.keyboard_add_dictation_term), actions.addDictationTerm).apply { tooltipText = contentDescription }
    private val buttons = mutableMapOf(
        KeyboardCommand.IMPROVE to improveButton,
        KeyboardCommand.CLIPBOARD to clipboardButton,
        KeyboardCommand.EMOJI to emojiButton,
        KeyboardCommand.SELECT_ALL to selectAllButton,
        KeyboardCommand.COPY to copyButton,
        KeyboardCommand.CUT to cutButton,
        KeyboardCommand.PASTE to pasteButton,
        KeyboardCommand.COMPACT to collapseButton,
        KeyboardCommand.SETTINGS to settingsButton,
        KeyboardCommand.FLOAT_KEYS to floatingButton,
        KeyboardCommand.DICTATION_DICTIONARY to dictionaryButton,
    )
    private var commandLayout: KeyboardCommandLayout? = null
    private val prefs = Appearance.prefs(context)
    val automaticEnabled get() = prefs.getBoolean(KeyboardPreferences.AUTO_COMMANDS, false)
    private var renderedShortcuts = emptyList<KeyboardStyleShortcut>()
    private var shortcutButtons = emptyMap<String, KeyboardEditIcon>()
    val hasCommands get() = KeyboardCommandLayout.hasCommands(prefs, actions.selfHostedEdits(), actions.splitState() != null) { actions.editState() != KeyboardEditState.UNAVAILABLE } || actions.shortcuts().isNotEmpty()
    private var tinted = false
    private var runningItem: String? = null
    val showsProgress get() = actions.editState() == KeyboardEditState.WORKING &&
        (runningItem in shortcutButtons || runningItem == KeyboardCommand.IMPROVE.name && improveButton.parent == commandRow)

    init {
        KeyboardCommandLayout.splitLegacyLayout(prefs)
        addView(commandStrip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        buttons.values.forEach { it.background = null }
        refreshOrder()
        visibility = GONE
    }

    private var grid: CommandSlots? = null

    fun fit(available: Int): CommandSlots {
        val n = commandRow.childCount
        val layout = commandLayout
        val slots = commandSlots(available, dp, ProductTokens.Size.TouchTarget.value, n,
            layout?.columnLimit ?: DEFAULT_COMMAND_COLUMNS, wideCommandRow(available, dp),
            layout?.position ?: KeyboardCommandPosition.CENTER)
        if (grid != slots) {
            grid = slots
            commandStrip.layoutParams.width = slots.viewport
            for (i in 0 until n) commandRow.getChildAt(i).layoutParams.width = slots.width(i)
            commandRow.minimumWidth = slots.boundary(n)
            commandRow.requestLayout()
        }
        return slots
    }

    // Temporary suggestions, undo and same-field restarts keep the user's scroll position.
    fun settleOpening(): Boolean {
        if (mode != KeyboardCommandMode.Opening) return false
        mode = KeyboardCommandMode.Editing
        return true
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        if (!isVisible) cursorRepeat.cancel()
        super.onVisibilityAggregated(isVisible)
    }

    override fun onCancelPendingInputEvents() {
        cursorRepeat.cancel()
        super.onCancelPendingInputEvents()
    }

    fun startInput(waitForSettings: Boolean) {
        cursorRepeat.cancel()
        caretMoves.reset()
        mode = if (waitForSettings) KeyboardCommandMode.Opening else KeyboardCommandMode.Editing
        waitingForWords = false
        commandStrip.scrollTo(0, 0)
    }

    fun toggle() {
        cursorRepeat.cancel()
        caretMoves.reset()
        mode = mode.toggle(visibility == VISIBLE)
        onModeChanged()
    }

    private fun stepCursor(key: String) {
        // Pressing a tool is explicit interaction even when the row opened automatically.
        mode = KeyboardCommandMode.Manual
        caretMoves.request(android.os.SystemClock.uptimeMillis())
        actions.moveCursor(key)
    }

    fun moveTo(selection: Boolean) {
        mode = mode.moveTo(selection)
    }

    fun reset(notify: Boolean = true) {
        cursorRepeat.cancel()
        caretMoves.reset()
        val wasOpen = manuallyOpen
        mode = KeyboardCommandMode.Editing
        if (wasOpen && notify) onModeChanged()
    }

    fun close() = reset()

    fun update(available: Boolean, p: Palette) {
        val clipboardAllowed = available && actions.clipboardAvailable()
        val retint = !tinted || p != palette
        if (retint) {
            palette = p
            tinted = true
            commandStrip.tint(p)
            buttons.values.forEach { KeyboardIcons.tintHeaderButton(it, p.muted) }
        }
        refreshOrder(retint)
        if (pasteButton.parent === commandRow) {
            pasteButton.bind(if (clipboardAllowed) actions.pasteTimestamp() else null, p)
        }
        clipboardButton.isEnabled = clipboardAllowed
        clipboardButton.alpha = if (clipboardAllowed) 1f else .38f
        if (!available) cursorRepeat.cancel()
        buttons[KeyboardCommand.LEFT]?.isEnabled = available
        buttons[KeyboardCommand.RIGHT]?.isEnabled = available
        emojiButton.isEnabled = available && actions.canOpenEmoji()
        emojiButton.alpha = if (emojiButton.isEnabled) 1f else .38f
        selectAllButton.isEnabled = available && actions.canSelectAll()
        selectAllButton.alpha = if (selectAllButton.isEnabled) 1f else .38f
        copyButton.isEnabled = available && actions.canCopySelection()
        copyButton.alpha = if (copyButton.isEnabled) 1f else .38f
        cutButton.isEnabled = copyButton.isEnabled
        cutButton.alpha = copyButton.alpha
        val dictionaryAllowed = actions.canAddDictationTerm()
        dictionaryButton.isEnabled = dictionaryAllowed
        dictionaryButton.alpha = if (dictionaryAllowed) 1f else .38f
        val state = if (available) actions.editState() else KeyboardEditState.UNAVAILABLE
        val busy = state == KeyboardEditState.WORKING
        if (!busy) runningItem = null
        val canEdit = available && !busy && state != KeyboardEditState.UNAVAILABLE
        val canChooseStyle = canEdit && actions.defaultEditAvailable()
        KeyboardIcons.tintHeaderButton(improve.view, p.muted)
        improve.render(enabled = available && !busy, muted = !canChooseStyle, busy = busy && runningItem == KeyboardCommand.IMPROVE.name,
            readyIcon = keyboardTextEditIcon(actions.selfHostedEdits()))
        shortcutButtons.forEach { (key, button) -> button.render(enabled = canChooseStyle, busy = busy && runningItem == key) }
    }


    private fun extraButton(command: KeyboardCommand): android.widget.ImageButton {
        val key = when (command) {
            KeyboardCommand.LEFT -> TABLET_CURSOR_LEFT
            KeyboardCommand.RIGHT -> TABLET_CURSOR_RIGHT
            else -> error("Missing command button $command")
        }
        return KeyboardIcons.headerButton(context, command.icon, context.getString(command.label)) {
            stepCursor(key)
        }.apply {
            cursorRepeat.bind(this, key)
            KeyboardIcons.tintHeaderButton(this, palette.muted)
        }
    }

    fun showsImprove() = KeyboardCommand.IMPROVE in KeyboardCommandLayout.read(prefs, actions.selfHostedEdits()).visible

    fun applyMenuStyle(style: KeyboardEditStyle, range: Pair<Int, Int>?, inTools: Boolean) =
        applyEdit(style.id, range, KeyboardCommand.IMPROVE.name.takeIf { inTools })

    fun activateStyle(shortcut: KeyboardStyleShortcut): Boolean =
        applyEdit(shortcut.style.id, actions.selection(), shortcut.key)

    private fun applyEdit(style: String, selection: Pair<Int, Int>?, item: String?): Boolean {
        val state = actions.editState()
        if (state == KeyboardEditState.WORKING || state == KeyboardEditState.UNAVAILABLE) return false
        runningItem = item
        actions.applyEdit(style, selection)
        if (actions.editState() != KeyboardEditState.WORKING) runningItem = null
        return true
    }

    private fun refreshOrder(retint: Boolean = false) {
        val layout = KeyboardCommandLayout.read(prefs, actions.selfHostedEdits())
        val shortcuts = actions.shortcuts()
        val detached = actions.keysFloating()
        if (detached != renderedFloating) {
            renderedFloating = detached
            floatingButton.setImageResource(if (detached) R.drawable.ic_keyboard_dock else R.drawable.ic_keyboard_float)
            floatingButton.contentDescription = context.getString(if (detached) R.string.keyboard_dock_keys else R.string.keyboard_float_keys)
            floatingButton.tooltipText = floatingButton.contentDescription
            KeyboardIcons.tintHeaderButton(floatingButton, palette.muted)
        }
        val split = actions.splitState()
        val visibilityChanged = (split == null) != (renderedSplit == null)
        if (split != null && (split != renderedSplit || layout != commandLayout) && KeyboardCommand.SPLIT.name !in layout.hidden) {
            splitButton.setImageResource(if (split) R.drawable.ic_keyboard_join else R.drawable.ic_keyboard_split)
            splitButton.contentDescription = context.getString(if (split) R.string.keyboard_join else R.string.keyboard_split)
            splitButton.tooltipText = splitButton.contentDescription
            KeyboardIcons.tintHeaderButton(splitButton, palette.muted)
            buttons[KeyboardCommand.SPLIT] = splitButton
        }
        renderedSplit = split
        if (layout == commandLayout && shortcuts == renderedShortcuts && !retint && !visibilityChanged) return
        val layoutChanged = layout != commandLayout
        commandLayout = layout
        (commandStrip.layoutParams as LayoutParams).gravity = Gravity.CENTER_VERTICAL or when (layout.position) {
            KeyboardCommandPosition.START -> Gravity.START
            KeyboardCommandPosition.END -> Gravity.END
            KeyboardCommandPosition.CENTER -> Gravity.CENTER_HORIZONTAL
        }
        renderedShortcuts = shortcuts
        val active = layout.items(shortcuts, selfHosted = actions.selfHostedEdits())
            .filterNot { it is KeyboardToolbarItem.Command && it.command == KeyboardCommand.SPLIT && split == null }
        val slot = (ProductTokens.Size.TouchTarget.value * dp).roundToInt()
        commandRow.minimumWidth = slot * active.size
        grid = null
        cursorRepeat.cancel()
        commandRow.removeAllViews()
        shortcutButtons = buildMap {
            for (item in active) {
                val button = when (item) {
                    is KeyboardToolbarItem.Command -> buttons.getOrPut(item.command) { extraButton(item.command) }
                    is KeyboardToolbarItem.Style -> {
                        val shortcut = KeyboardEditIcon(context, item.name(context), item.icon) {
                            activateStyle(item.shortcut)
                        }
                        put(item.key, shortcut)
                        shortcut.view.apply { KeyboardIcons.tintHeaderButton(this, item.ink(palette)) }
                    }
                }
                commandRow.addView(button, LinearLayout.LayoutParams(slot, LayoutParams.MATCH_PARENT))
            }
        }
        if (layoutChanged) commandStrip.scrollTo(0, 0)
    }

    fun signalEditFailure() = improve.signalFailure()

}
