// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.SharedPreferences
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.product.ui.ProductTokens
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.KeyboardEditIcon
import ru.govorun.keyboard.editor.keyboardTextEditIcon
import ru.govorun.keyboard.ui.KeyboardStyleShortcut
import ru.govorun.keyboard.ui.KeyboardToolbarItem

enum class KeyboardEditState { UNAVAILABLE, READY, WORKING, UNDO, REDO }

class KeyboardToolActions internal constructor(
    internal val editState: () -> KeyboardEditState = { KeyboardEditState.UNAVAILABLE },
    internal val clipboardAvailable: () -> Boolean = { false },
    internal val clipboard: () -> Unit = {},
    internal val canSelectAll: () -> Boolean = { false },
    internal val selectAll: () -> Unit = {},
    internal val canCopySelection: () -> Boolean = { false },
    internal val copySelection: () -> Unit = {},
    internal val canAddDictationTerm: () -> Boolean = { false },
    internal val addDictationTerm: () -> Unit = {},
    internal val defaultEditAvailable: () -> Boolean = { false },
    internal val selfHostedEdits: () -> Boolean = { false },
    internal val shortcuts: () -> List<KeyboardStyleShortcut> = { emptyList() },
    internal val selection: () -> Pair<Int, Int>? = { null },
    internal val contextualRange: () -> Pair<Int, Int>? = { null },
    internal val shortEditMinimum: () -> Int? = { null },
    internal val editorRange: () -> Pair<Int, Int>? = { null },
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
    COMPACT(R.string.keyboard_compact_panel, R.drawable.ic_keyboard),
    SETTINGS(R.string.keyboard_command_settings, R.drawable.ic_keyboard_settings),
    DICTATION_DICTIONARY(R.string.keyboard_add_dictation_term, com.product.ui.R.drawable.ic_dict_tile),
    SELECT_ALL(R.string.keyboard_select_all, R.drawable.ic_keyboard_select_all),
    COPY(R.string.keyboard_copy_selection, R.drawable.ic_keyboard_copy);

    companion object {
        const val ORDER = "keyboard_command_order"

    }
}

internal enum class KeyboardCommandPosition(val label: Int, val gravity: Int) {
    START(R.string.keyboard_command_align_start, Gravity.START),
    CENTER(R.string.keyboard_command_align_center, Gravity.CENTER_HORIZONTAL),
    END(R.string.keyboard_command_align_end, Gravity.END),
}

internal data class KeyboardCommandLayout(
    val order: List<String>,
    val hidden: Set<String>,
    val position: KeyboardCommandPosition,
) {
    val commands get() = order.mapNotNull { key -> KeyboardCommand.entries.firstOrNull { it.name == key } }
    val visible get() = commands.filterNot { it.name in hidden }

    fun show(command: KeyboardCommand) =
        copy(order = (order - command.name) + command.name, hidden = hidden - command.name)
    fun hide(command: KeyboardCommand) = copy(hidden = hidden + command.name)

    fun items(shortcuts: List<KeyboardStyleShortcut>, includeImprove: Boolean = true,
              selfHosted: Boolean = false): List<KeyboardToolbarItem> {
        val active = visible.filter { it != KeyboardCommand.IMPROVE || includeImprove }
            .map { KeyboardToolbarItem.Command(it, selfHosted) } + shortcuts.map { KeyboardToolbarItem.Style(it) }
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
            .putStringSet(scoped(HIDDEN, selfHosted), hidden).putString(scoped(POSITION, selfHosted), position.name)

    companion object {
        private const val HIDDEN = "keyboard_commands_hidden"
        private const val POSITION = "keyboard_commands_position"
        private const val OWN_SUFFIX = "_self_hosted"
        private val keys = listOf(KeyboardCommand.ORDER, HIDDEN, POSITION)
        private val hiddenByDefault = setOf(KeyboardCommand.DICTATION_DICTIONARY.name,
            KeyboardCommand.SELECT_ALL.name, KeyboardCommand.COPY.name)
        private fun scoped(key: String, selfHosted: Boolean) = if (selfHosted) key + OWN_SUFFIX else key
        fun isPreference(key: String?) = key in keys || key?.removeSuffix(OWN_SUFFIX) in keys
        fun defaults() = KeyboardCommandLayout(KeyboardCommand.entries.map(KeyboardCommand::name),
            hiddenByDefault, KeyboardCommandPosition.CENTER)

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

        fun hasCommands(prefs: SharedPreferences, selfHosted: Boolean, hasEdits: () -> Boolean): Boolean {
            val hidden = readHidden(prefs, selfHosted, prefs.getString(scoped(KeyboardCommand.ORDER, selfHosted), null))
            return KeyboardCommand.entries.any { it != KeyboardCommand.IMPROVE && it.name !in hidden } ||
                KeyboardCommand.IMPROVE.name !in hidden && hasEdits()
        }

        fun read(prefs: SharedPreferences, selfHosted: Boolean, sourceSelfHosted: Boolean = selfHosted): KeyboardCommandLayout {
            val saved = prefs.getString(scoped(KeyboardCommand.ORDER, sourceSelfHosted), null)
            val position = prefs.getString(scoped(POSITION, sourceSelfHosted), null)
            val keys = saved?.split(',').orEmpty().filter(String::isNotEmpty)
            val order = keys.mapNotNull { key ->
                when (key) {
                    "EDIT" -> KeyboardCommand.IMPROVE.name.takeUnless(keys::contains)
                    else -> key
                }
            }
            return KeyboardCommandLayout(
                (order.filterNot { it.startsWith("style:") && it.startsWith("style:own:") != selfHosted } +
                    defaults().order).distinct(),
                readHidden(prefs, sourceSelfHosted, saved),
                KeyboardCommandPosition.entries.firstOrNull { it.name == position } ?: KeyboardCommandPosition.CENTER,
            )
        }

        private fun readHidden(prefs: SharedPreferences, selfHosted: Boolean, savedOrder: String?): Set<String> {
            val savedKeys = savedOrder?.split(',').orEmpty()
            val storedHidden = prefs.getStringSet(scoped(HIDDEN, selfHosted), null).orEmpty()
            val hidden = storedHidden + (hiddenByDefault - savedKeys.toSet())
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
    openEditStyles: (View) -> Unit,
    private val onModeChanged: () -> Unit,
) : FrameLayout(context) {
    private var manuallyOpen = false
    val open get() = manuallyOpen
    private var palette = Appearance.palette(context)
    private val dp = resources.displayMetrics.density

    private val commandRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val commandStrip = HorizontalScrollView(context).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(commandRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }
    private val improve = KeyboardEditIcon(context) {}
    private val improveButton = improve.view.apply { setOnClickListener(openEditStyles) }
    private val clipboardButton = KeyboardIcons.headerButton(context, KeyboardCommand.CLIPBOARD.icon,
        context.getString(R.string.keyboard_clipboard), actions.clipboard)
    private val selectAllButton = KeyboardIcons.headerButton(context, KeyboardCommand.SELECT_ALL.icon,
        context.getString(R.string.keyboard_select_all), actions.selectAll).apply { tooltipText = contentDescription }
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
        KeyboardCommand.SELECT_ALL to selectAllButton,
        KeyboardCommand.COPY to copyButton,
        KeyboardCommand.COMPACT to collapseButton,
        KeyboardCommand.SETTINGS to settingsButton,
        KeyboardCommand.DICTATION_DICTIONARY to dictionaryButton,
    )
    private var commandLayout: KeyboardCommandLayout? = null
    private val prefs = Appearance.prefs(context)
    private var renderedEditAvailable = false
    private var renderedShortcuts = emptyList<KeyboardStyleShortcut>()
    private var shortcutButtons = emptyMap<String, KeyboardEditIcon>()
    val hasCommands get() = KeyboardCommandLayout.hasCommands(prefs, actions.selfHostedEdits()) { actions.editState() != KeyboardEditState.UNAVAILABLE } || actions.shortcuts().isNotEmpty()
    private var tinted = false
    private var runningItem: String? = null
    val showsProgress get() = open && actions.editState() == KeyboardEditState.WORKING &&
        (runningItem in shortcutButtons || runningItem == KeyboardCommand.IMPROVE.name && improveButton.parent == commandRow)

    init {
        KeyboardCommandLayout.splitLegacyLayout(prefs)
        addView(commandStrip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buttons.values.forEach { it.background = null }
        refreshOrder()
        visibility = GONE
    }

    /** The history action occupies one side. Balance the other side while all commands still fit. */
    fun viewportWidth(availableDp: Float, actionDp: Float): Float {
        if (commandLayout?.position != KeyboardCommandPosition.CENTER) return availableDp
        val freeDp = (availableDp - commandRow.minimumWidth / dp).coerceAtLeast(0f)
        return availableDp - minOf(actionDp, freeDp)
    }

    fun toggle() {
        if (open) {
            reset()
        } else {
            manuallyOpen = true
            onModeChanged()
        }
    }

    fun reset() {
        val wasOpen = open
        manuallyOpen = false
        if (wasOpen) onModeChanged()
    }

    fun close() = reset()

    fun update(available: Boolean, p: Palette) {
        val clipboardAllowed = available && actions.clipboardAvailable()
        if (!open) return
        val retint = !tinted || p != palette
        if (retint) {
            palette = p
            tinted = true
            buttons.values.forEach { KeyboardIcons.tintHeaderButton(it, p.muted) }
        }
        refreshOrder(retint)
        clipboardButton.isEnabled = clipboardAllowed
        clipboardButton.alpha = if (clipboardAllowed) 1f else .38f
        selectAllButton.isEnabled = available && actions.canSelectAll()
        selectAllButton.alpha = if (selectAllButton.isEnabled) 1f else .38f
        copyButton.isEnabled = available && actions.canCopySelection()
        copyButton.alpha = if (copyButton.isEnabled) 1f else .38f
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
        shortcutButtons.forEach { (key, button) -> button.render(enabled = canEdit, busy = busy && runningItem == key) }
    }

    private fun hasEdits() = actions.defaultEditAvailable()

    fun offersEdits() = hasEdits() && showsImprove()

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
        val includeEdit = manuallyOpen || actions.defaultEditAvailable()
        if (layout == commandLayout && shortcuts == renderedShortcuts && includeEdit == renderedEditAvailable && !retint) return
        commandLayout = layout
        renderedEditAvailable = includeEdit
        renderedShortcuts = shortcuts
        val active = layout.items(shortcuts, includeEdit)
        val slot = (ProductTokens.Size.TouchTarget.value * dp).roundToInt()
        commandRow.minimumWidth = slot * active.size
        commandRow.gravity = Gravity.CENTER_VERTICAL or layout.position.gravity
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
        commandStrip.scrollTo(0, 0)
    }

    fun signalEditFailure() = improve.signalFailure()

}
