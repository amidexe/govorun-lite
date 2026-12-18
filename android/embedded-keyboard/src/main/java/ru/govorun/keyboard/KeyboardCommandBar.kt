// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.SharedPreferences
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.KeyboardEditIcon
import ru.govorun.keyboard.editor.keyboardTextEditIcon
import ru.govorun.keyboard.ui.HEADER_SCROLL_FADE_DP
import ru.govorun.keyboard.ui.KeyboardCommandStrip
import ru.govorun.keyboard.ui.KeyboardEditingStyles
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
    COMPACT(R.string.keyboard_compact_panel, R.drawable.ic_keyboard),
    SETTINGS(R.string.keyboard_command_settings, R.drawable.ic_keyboard_settings),
    DICTATION_DICTIONARY(R.string.keyboard_add_dictation_term, R.drawable.ic_keyboard_dictionary_add),
    SELECT_ALL(R.string.keyboard_select_all, R.drawable.ic_keyboard_select_all),
    COPY(R.string.keyboard_copy_selection, R.drawable.ic_keyboard_copy),
    PASTE(R.string.keyboard_clipboard_insert, R.drawable.ic_keyboard_quick_paste),
    CUT(R.string.keyboard_cut_selection, R.drawable.ic_keyboard_cut);

    companion object {
        const val ORDER = "keyboard_command_order"

    }
}

internal enum class KeyboardCommandPosition { START, CENTER, END }

internal data class KeyboardCommandLayout(
    val order: List<String>,
    val hidden: Set<String>,
    val position: KeyboardCommandPosition = KeyboardCommandPosition.CENTER,
    val expanded: Boolean = false,
) {
    val columnLimit get() = if (expanded) 0 else DEFAULT_COMMAND_COLUMNS
    val commands get() = order.mapNotNull { key -> KeyboardCommand.entries.firstOrNull { it.name == key } }
    val visible get() = commands.filterNot { it.name in hidden }

    fun show(command: KeyboardCommand) =
        copy(order = (order - command.name) + command.name, hidden = hidden - command.name)
    fun hide(command: KeyboardCommand) = copy(hidden = hidden + command.name)

    fun items(shortcuts: List<KeyboardStyleShortcut>, selfHosted: Boolean = false): List<KeyboardToolbarItem> {
        val active = visible.map { KeyboardToolbarItem.Command(it, selfHosted) } + shortcuts.map { KeyboardToolbarItem.Style(it) }
        val byKey = active.associateBy(KeyboardToolbarItem::key)
        return (order.mapNotNull(byKey::get) + active).distinctBy(KeyboardToolbarItem::key)
    }

    fun move(active: List<KeyboardToolbarItem>, from: Int, to: Int): KeyboardCommandLayout {
        if (from !in active.indices || to !in active.indices || from == to) return this
        val reordered = active.map(KeyboardToolbarItem::key).toMutableList()
        reordered.add(to, reordered.removeAt(from))
        return copy(order = reordered + order.filterNot(reordered::contains))
    }

    fun add(shortcut: KeyboardStyleShortcut) = copy(order = (order - shortcut.key) + shortcut.key)
    fun remove(shortcut: KeyboardStyleShortcut) = copy(order = order - shortcut.key)

    fun write(editor: SharedPreferences.Editor, selfHosted: Boolean) =
        editor.putString(scoped(KeyboardCommand.ORDER, selfHosted), order.joinToString(","))
            .putStringSet(scoped(HIDDEN, selfHosted), hidden)
            .putString(scoped(POSITION, selfHosted), position.name)
            .putBoolean(scoped(EXPANDED, selfHosted), expanded)

    companion object {
        private const val POSITION = "keyboard_commands_position"
        private const val HIDDEN = "keyboard_commands_hidden"
        private const val EXPANDED = "keyboard_commands_expanded"
        private const val OWN_SUFFIX = "_self_hosted"
        private val keys = listOf(KeyboardCommand.ORDER, HIDDEN, POSITION, EXPANDED)
        private val commandNames = KeyboardCommand.entries.map(KeyboardCommand::name)
        private val hiddenByDefault = setOf(KeyboardCommand.DICTATION_DICTIONARY.name,
            KeyboardCommand.SELECT_ALL.name, KeyboardCommand.COPY.name, KeyboardCommand.PASTE.name,
            KeyboardCommand.CUT.name)
        private fun scoped(key: String, selfHosted: Boolean) = if (selfHosted) key + OWN_SUFFIX else key
        fun isPreference(key: String?) = key in keys || key?.removeSuffix(OWN_SUFFIX) in keys
        fun defaults() = KeyboardCommandLayout(commandNames, hiddenByDefault)

        // The previous version saved both layouts together. Snapshot that layout
        // before either panel can be edited, keeping the original Govorun keys.
        @Synchronized
        fun splitLegacyLayout(prefs: SharedPreferences) {
            if (prefs.contains(scoped(KeyboardCommand.ORDER, true))) return
            val layout = read(prefs, selfHosted = true, sourceSelfHosted = false)
            val editor = prefs.edit()
            layout.write(editor, selfHosted = true).apply()
        }

        fun reset(editor: SharedPreferences.Editor, selfHosted: Boolean) {
            keys.forEach { editor.remove(scoped(it, selfHosted)) }
            if (selfHosted) editor.putString(scoped(KeyboardCommand.ORDER, true), "")
        }

        fun pastePinned(prefs: SharedPreferences, selfHosted: Boolean): Boolean {
            val name = KeyboardCommand.PASTE.name
            val order = prefs.getString(scoped(KeyboardCommand.ORDER, selfHosted), null) ?: return false
            if (name in prefs.getStringSet(scoped(HIDDEN, selfHosted), null).orEmpty()) return false
            // Check whole keys without splitting the saved order on every keystroke.
            var start = 0
            while (start < order.length) {
                val end = order.indexOf(',', start).let { if (it < 0) order.length else it }
                if (end - start == name.length && order.startsWith(name, start)) return true
                start = end + 1
            }
            return false
        }

        fun hasCommands(prefs: SharedPreferences, selfHosted: Boolean, hasEdits: () -> Boolean): Boolean {
            val hidden = readHidden(prefs, selfHosted, prefs.getString(scoped(KeyboardCommand.ORDER, selfHosted), null))
            return KeyboardCommand.entries.any { it != KeyboardCommand.IMPROVE && it.name !in hidden } ||
                KeyboardCommand.IMPROVE.name !in hidden && hasEdits()
        }

        fun read(prefs: SharedPreferences, selfHosted: Boolean, sourceSelfHosted: Boolean = selfHosted): KeyboardCommandLayout {
            val saved = prefs.getString(scoped(KeyboardCommand.ORDER, sourceSelfHosted), null)
            val keys = saved?.split(',').orEmpty().filter(String::isNotEmpty)
            val order = keys.mapNotNull { key ->
                when (key) {
                    "EDIT" -> KeyboardCommand.IMPROVE.name.takeUnless(keys::contains)
                    else -> key
                }
            }
            val position = prefs.getString(scoped(POSITION, sourceSelfHosted), null)
            val all = (order.filterNot { it.startsWith("style:") && it.startsWith("style:own:") != selfHosted } +
                commandNames).distinct()
            val hidden = readHidden(prefs, sourceSelfHosted, saved)
            val expandedKey = scoped(EXPANDED, sourceSelfHosted)
            // Preserve a previously customised long row. Once saved, the switch takes precedence over its length.
            val expanded = if (prefs.contains(expandedKey)) prefs.getBoolean(expandedKey, false)
            else !saved.isNullOrEmpty() && all.count { key ->
                key !in hidden && (key in commandNames || key.startsWith("style:") &&
                    KeyboardEditingStyles.isPinned(prefs, key.removePrefix("style:")))
            } > DEFAULT_COMMAND_COLUMNS
            return KeyboardCommandLayout(
                all, hidden,
                KeyboardCommandPosition.entries.firstOrNull { it.name == position } ?: KeyboardCommandPosition.CENTER,
                expanded,
            )
        }

        private fun readHidden(prefs: SharedPreferences, selfHosted: Boolean, savedOrder: String?): Set<String> {
            val savedKeys = savedOrder?.split(',').orEmpty()
            val storedHidden = prefs.getStringSet(scoped(HIDDEN, selfHosted), null).orEmpty()
            // A saved layout lists every command known at the time, including hidden ones.
            // Keep new commands available in settings. An absent or reset layout uses today's defaults.
            val hidden = if (savedOrder.isNullOrEmpty()) storedHidden + hiddenByDefault
                else commandNames.filterNotTo(storedHidden.toMutableSet(), savedKeys::contains)
            // When the two old buttons were configured separately, preserve either visible action.
            return if ("EDIT" !in hidden && "EDIT" in savedKeys) {
                hidden - KeyboardCommand.IMPROVE.name
            } else hidden - "EDIT"
        }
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

    private val commandRow = LinearLayout(context).apply { gravity = Gravity.CENTER }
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
    private val collapseButton = KeyboardIcons.headerButton(context, KeyboardCommand.COMPACT.icon,
        context.getString(R.string.keyboard_fold_action)) {}.apply {
        setOnClickListener { toggleMode() }
        setOnLongClickListener(openModes)
    }
    private val settingsButton = KeyboardIcons.headerButton(context, KeyboardCommand.SETTINGS.icon,
        context.getString(R.string.keyboard_command_settings), settings)
    private val dictionaryButton = KeyboardIcons.headerButton(context, KeyboardCommand.DICTATION_DICTIONARY.icon,
        context.getString(R.string.keyboard_add_dictation_term), actions.addDictationTerm).apply { tooltipText = contentDescription }
    private val buttons = mapOf(
        KeyboardCommand.IMPROVE to improveButton,
        KeyboardCommand.CLIPBOARD to clipboardButton,
        KeyboardCommand.EMOJI to emojiButton,
        KeyboardCommand.SELECT_ALL to selectAllButton,
        KeyboardCommand.COPY to copyButton,
        KeyboardCommand.CUT to cutButton,
        KeyboardCommand.PASTE to pasteButton,
        KeyboardCommand.COMPACT to collapseButton,
        KeyboardCommand.SETTINGS to settingsButton,
        KeyboardCommand.DICTATION_DICTIONARY to dictionaryButton,
    )
    private var commandLayout: KeyboardCommandLayout? = null
    private val prefs = Appearance.prefs(context)
    val automaticEnabled get() = prefs.getBoolean(KeyboardPreferences.AUTO_COMMANDS, false)
    private var renderedShortcuts = emptyList<KeyboardStyleShortcut>()
    private var shortcutButtons = emptyMap<String, KeyboardEditIcon>()
    val hasCommands get() = KeyboardCommandLayout.hasCommands(prefs, actions.selfHostedEdits()) { actions.editState() != KeyboardEditState.UNAVAILABLE } || actions.shortcuts().isNotEmpty()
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
        val slots = commandSlots(available, dp, ProductTokens.Size.TouchTarget.value, n, commandLayout?.columnLimit ?: DEFAULT_COMMAND_COLUMNS)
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

    fun startInput(waitForSettings: Boolean) {
        mode = if (waitForSettings) KeyboardCommandMode.Opening else KeyboardCommandMode.Editing
        waitingForWords = false
        commandStrip.scrollTo(0, 0)
    }

    fun toggle() {
        mode = mode.toggle(visibility == VISIBLE)
        onModeChanged()
    }

    fun moveTo(selection: Boolean) {
        mode = mode.moveTo(selection)
    }

    fun reset(notify: Boolean = true) {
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
        if (layout == commandLayout && shortcuts == renderedShortcuts && !retint) return
        val layoutChanged = layout != commandLayout
        commandLayout = layout
        (commandStrip.layoutParams as LayoutParams).gravity = Gravity.CENTER_VERTICAL or when (layout.position) {
            KeyboardCommandPosition.START -> Gravity.START
            KeyboardCommandPosition.END -> Gravity.END
            KeyboardCommandPosition.CENTER -> Gravity.CENTER_HORIZONTAL
        }
        renderedShortcuts = shortcuts
        val active = layout.items(shortcuts, selfHosted = actions.selfHostedEdits())
        val slot = (ProductTokens.Size.TouchTarget.value * dp).roundToInt()
        commandRow.minimumWidth = slot * active.size
        grid = null
        commandRow.removeAllViews()
        shortcutButtons = buildMap {
            for (item in active) {
                val button = when (item) {
                    is KeyboardToolbarItem.Command -> buttons.getValue(item.command)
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
