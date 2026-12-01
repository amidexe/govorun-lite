// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowCounterClockwise
import com.adamglin.phosphoricons.regular.MinusCircle
import com.adamglin.phosphoricons.regular.PlusCircle
import com.product.ui.ProductAlertDialog
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.SettingsLinkRow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R

@Composable
internal fun KeyboardToolbarSettings(
    prefs: SharedPreferences, provider: EmbeddedVoiceProvider, onEditShortcut: (KeyboardStyleShortcut) -> Unit,
) {
    var toolbar by remember(provider) {
        mutableStateOf(KeyboardToolbarSnapshot(provider.keyboardEditStyles(), provider.keyboardControlsOnLeft, provider.keyboardUsesOwnServer))
    }
    var sideEditable by remember(provider) { mutableStateOf(false) }
    LaunchedEffect(provider) {
        toolbar = provider.keyboardToolbarSettings()
        sideEditable = true
    }
    val catalog = toolbar.styles
    val selfHosted = toolbar.selfHosted
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choosingSide by remember { mutableStateOf(false) }
    val sideTitle = stringResource(R.string.keyboard_bird_position)
    val left = stringResource(R.string.keyboard_command_align_start)
    val right = stringResource(R.string.keyboard_command_align_end)
    val sideLabel: (Boolean) -> String = { onLeft -> if (onLeft) left else right }
    val palette = Appearance.palette(context)
    var layout by remember(prefs, selfHosted) {
        KeyboardCommandLayout.splitLegacyLayout(prefs)
        mutableStateOf(KeyboardCommandLayout.read(prefs, selfHosted))
    }
    var revision by remember(prefs, selfHosted) { mutableIntStateOf(0) }
    val shortcuts = remember(prefs, catalog, revision) { KeyboardEditingStyles.shortcuts(prefs, catalog) }
    var choosingStyle by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val customized = remember(prefs, selfHosted, revision) {
        layout != KeyboardCommandLayout.defaults() || prefs.all.keys.any { KeyboardEditingStyles.isShortcutPreference(it, selfHosted) }
    }
    fun save(next: KeyboardCommandLayout, editShortcut: (SharedPreferences.Editor) -> Unit = {}) {
        val editor = prefs.edit()
        editShortcut(editor)
        next.write(editor, selfHosted).apply()
        layout = next
        revision++
    }
    val active = layout.items(shortcuts, selfHosted = selfHosted)
    val move: (Int, Int) -> Unit = { from, to -> save(layout.move(active, from, to)) }
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        ToolbarCaption(stringResource(if (selfHosted) R.string.keyboard_own_command_preview else R.string.keyboard_command_preview))
        ToolbarPreview(layout, active, palette, toolbar.birdOnLeft, move, onEditShortcut)
        SettingsCells(1) {
            SettingsLinkRow(title = sideTitle, value = sideLabel(toolbar.birdOnLeft), enabled = sideEditable,
                onClick = { choosingSide = true })
        }
    }
    if (choosingSide) ProductChoiceSheet(
        title = sideTitle,
        selected = toolbar.birdOnLeft,
        options = listOf(true, false),
        optionLabel = sideLabel,
        onSelected = { onLeft ->
            if (toolbar.birdOnLeft != onLeft) {
                sideEditable = false
                scope.launch {
                    if (provider.setKeyboardControlsOnLeft(onLeft)) {
                        toolbar = toolbar.copy(birdOnLeft = onLeft)
                        KeyboardService.instance?.takeIf { it.isInputViewShown }?.refreshKeyboardSettings()
                    } else context.mainExecutor.execute {
                        Toast.makeText(context, R.string.keyboard_bird_position_save_failed, Toast.LENGTH_SHORT).show()
                    }
                    sideEditable = true
                }
            }
        },
        onDismissRequest = { choosingSide = false },
    )
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
        ToolbarCaption(stringResource(R.string.keyboard_command_alignment))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
            KeyboardCommandPosition.entries.forEach { position ->
                FilterChip(
                    selected = position == layout.position,
                    onClick = { save(layout.copy(position = position)) },
                    label = { Text(stringResource(position.label)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    if (active.isNotEmpty()) {
        KeyboardReorderRows(active, stringResource(R.string.keyboard_command_active), label = { it.name(context) },
            move = move) { item, modifier, handle ->
            CommandRow(item, palette, modifier) {
                if (item is KeyboardToolbarItem.Style) {
                    IconButton(onClick = { onEditShortcut(item.shortcut) }) {
                        Icon(painterResource(R.drawable.ic_clipboard_edit),
                            stringResource(R.string.keyboard_shortcut_customize, item.name(context)), Modifier.size(20.dp))
                    }
                }
                handle()
                IconButton(onClick = {
                    when (item) {
                        is KeyboardToolbarItem.Command -> save(layout.hide(item.command))
                        is KeyboardToolbarItem.Style -> save(layout.remove(item.shortcut)) { editor ->
                            KeyboardEditingStyles.removeShortcut(editor, item.shortcut)
                        }
                    }
                }) {
                    Icon(PhosphorIcons.Regular.MinusCircle,
                        stringResource(R.string.keyboard_command_remove, item.name(context)), Modifier.size(21.dp))
                }
            }
        }
    }
    val available = layout.commands - layout.visible.toSet()
    val unassigned = catalog.filter { style -> shortcuts.none { it.style.id == style.id } }
    val rows = available.size + if (unassigned.isEmpty()) 0 else 1
    SettingsCells(rows, title = stringResource(R.string.keyboard_command_available)) { index ->
        if (index == available.size) {
            SettingsLinkRow(PhosphorIcons.Regular.PlusCircle, stringResource(R.string.keyboard_shortcut_add),
                onClick = { choosingStyle = true })
        } else {
            val command = available[index]
            CommandRow(KeyboardToolbarItem.Command(command, selfHosted), palette) {
                IconButton(onClick = { save(layout.show(command)) }) {
                    Icon(PhosphorIcons.Regular.PlusCircle,
                        stringResource(R.string.keyboard_command_add, stringResource(command.label)), Modifier.size(21.dp))
                }
            }
        }
    }
    if (customized) {
        SettingsCells(1, title = "Исходная раскладка") {
            SettingsLinkRow(PhosphorIcons.Regular.ArrowCounterClockwise, stringResource(R.string.keyboard_toolbar_reset),
                onClick = { confirmReset = true })
        }
    }
    if (confirmReset) {
        ProductAlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.keyboard_toolbar_reset)) },
            text = { Text(stringResource(R.string.keyboard_toolbar_reset_summary)) },
            confirmButton = {
                TextButton(onClick = {
                    val editor = prefs.edit()
                    KeyboardCommandLayout.reset(editor, selfHosted)
                    KeyboardEditingStyles.resetShortcuts(prefs, editor, selfHosted)
                    editor.apply()
                    layout = KeyboardCommandLayout.read(prefs, selfHosted)
                    revision++
                    confirmReset = false
                }) { Text(stringResource(R.string.keyboard_toolbar_reset_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    if (choosingStyle) ChooseKeyboardShortcutStyle(unassigned, onDismiss = { choosingStyle = false }) { style ->
        val shortcut = KeyboardStyleShortcut(style)
        save(layout.add(shortcut)) { editor -> KeyboardEditingStyles.saveShortcut(editor, shortcut) }
        choosingStyle = false
    }
}

@Composable
private fun ToolbarCaption(text: String) {
    Text(
        text, modifier = Modifier.padding(horizontal = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun CommandRow(
    item: KeyboardToolbarItem,
    palette: Palette,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Action)
            .padding(start = ProductTokens.Settings.RowInset, end = ProductTokens.Spacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg),
    ) {
        val tint = if (item is KeyboardToolbarItem.Style && item.shortcut.tone != ShortcutTone.THEME)
            Color(item.ink(palette)) else MaterialTheme.colorScheme.onSurfaceVariant
        Icon(painterResource(item.icon), null, Modifier.size(22.dp), tint = tint)
        Text(item.name(LocalContext.current), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        actions()
    }
}

@Composable
private fun ToolbarPreview(
    layout: KeyboardCommandLayout,
    items: List<KeyboardToolbarItem>,
    palette: Palette,
    birdOnLeft: Boolean,
    onMove: (Int, Int) -> Unit,
    onEdit: (KeyboardStyleShortcut) -> Unit,
) {
    val ink = Color(palette.muted)
    val slot = ProductTokens.Size.TouchTarget
    val birdAtStart = birdOnLeft != (LocalLayoutDirection.current == LayoutDirection.Rtl)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(palette.background),
        shape = RoundedCornerShape(ProductTokens.Radius.Lg),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(2.dp)) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                PreviewIcon(if (birdAtStart) R.drawable.ic_govorun_bird else R.drawable.ic_keyboard_tools, ink, 36.dp)
                val alignment = when (layout.position) {
                    KeyboardCommandPosition.START -> Alignment.CenterStart
                    KeyboardCommandPosition.CENTER -> Alignment.Center
                    KeyboardCommandPosition.END -> Alignment.CenterEnd
                }
                Box(Modifier.weight(1f).height(44.dp).clipToBounds(), contentAlignment = alignment) {
                    PreviewCommands(items, palette, onMove, onEdit)
                }
                PreviewIcon(if (birdAtStart) R.drawable.ic_keyboard_tools else R.drawable.ic_govorun_bird, ink, 36.dp)
            }
            AndroidView(
                factory = { context ->
                    FrameLayout(context).apply {
                        clipChildren = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        val keyboard = KeyboardSurface(context, {}, {}, {}, startDeleteRepeat = { null })
                        keyboard.isEnabled = false
                        keyboard.setOnTouchListener { _, _ -> true }
                        addView(keyboard, FrameLayout.LayoutParams(-1, -2))
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp).clipToBounds(),
            )
        }
    }
}

@Composable
private fun PreviewCommands(
    items: List<KeyboardToolbarItem>,
    palette: Palette,
    onMove: (Int, Int) -> Unit,
    onEdit: (KeyboardStyleShortcut) -> Unit,
) {
    val move by rememberUpdatedState(onMove)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val width = ProductTokens.Size.TouchTarget
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        items.forEachIndexed { index, item -> key(item.key) {
            var dragging by remember { mutableStateOf(false) }
            var offset by remember { mutableFloatStateOf(0f) }
            val name = item.name(LocalContext.current)
            val click = if (item is KeyboardToolbarItem.Style) {
                val editLabel = stringResource(R.string.keyboard_shortcut_customize, name)
                Modifier.clickable(onClickLabel = editLabel) { onEdit(item.shortcut) }
            } else Modifier
            PreviewIcon(item.icon, Color(item.ink(palette)), width,
                modifier = Modifier.zIndex(if (dragging) 1f else 0f)
                    .offset { IntOffset(offset.roundToInt(), 0) }
                    .background(if (dragging) Color(palette.key) else Color.Transparent, RoundedCornerShape(8.dp))
                    .then(click)
                    .semantics { contentDescription = name }
                    .pointerInput(item.key, index, items.size, direction) {
                        val slotPx = width.toPx()
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragging = true },
                            onDragCancel = { dragging = false; offset = 0f },
                            onDragEnd = {
                                val target = (index + (offset * direction / slotPx).roundToInt()).coerceIn(items.indices)
                                dragging = false
                                offset = 0f
                                if (target != index) move(index, target)
                            },
                        ) { change, delta ->
                            change.consume()
                            val next = (offset + delta.x) * direction
                            offset = next.coerceIn(-index * slotPx, (items.lastIndex - index) * slotPx) * direction
                        }
                    })
        } }
    }
}

@Composable
private fun PreviewIcon(
    icon: Int,
    tint: Color,
    width: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier.size(width, 44.dp), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = tint)
    }
}
