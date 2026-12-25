// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import com.adamglin.phosphoricons.regular.CaretRight
import com.adamglin.phosphoricons.regular.MinusCircle
import com.adamglin.phosphoricons.regular.PlusCircle
import com.product.ui.FeedSectionHeader
import com.product.ui.ProductAlertDialog
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.SettingsInfoRow
import com.product.ui.SettingsLinkRow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R


@Composable
internal fun KeyboardToolbarSettings(
    prefs: SharedPreferences, provider: EmbeddedVoiceProvider, onEditShortcut: (KeyboardStyleShortcut) -> Unit,
    autoCommands: Boolean, suggestionPosition: Boolean?, onPosition: (Boolean) -> Unit,
    onAutoCommands: (Boolean) -> Unit,
    wideOptions: @Composable () -> Unit,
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
    var choosingBirdSide by remember { mutableStateOf(false) }
    var choosingPosition by remember { mutableStateOf(false) }
    val positionTitle = stringResource(R.string.keyboard_commands_position)
    val center = stringResource(R.string.keyboard_command_align_center)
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
    var adding by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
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
    val header = keyboardHeaderWidth()
    val density = LocalDensity.current.density
    val wide = splitWingWidth(header.toFloat(), density) > 0f
    // The editor always offers split, even where the live preview cannot show it.
    val preview = if (wide) active else active.filterNot { it.key == KeyboardCommand.SPLIT.name }
    val grid = commandSlots(commandContentWidth(header, density), density, ProductTokens.Size.TouchTarget.value,
        preview.size, layout.columnLimit, wide, layout.position)
    val previewScroll = remember(grid, toolbar.birdOnLeft, preview.map { it.key }) { ScrollState(0) }
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        val title = stringResource(if (selfHosted) R.string.keyboard_own_command_preview else R.string.keyboard_command_preview)
        ToolbarCaption(title, preview.size > grid.columns)
        ToolbarPreview(provider, preview, palette, toolbar.birdOnLeft, layout.position, grid, previewScroll,
            { from, to -> move(active.indexOf(preview[from]), active.indexOf(preview[to])) }, onEditShortcut)
    }
    if (choosingBirdSide) ProductChoiceSheet(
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
        onDismissRequest = { choosingBirdSide = false },
    )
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
    if (available.isNotEmpty() || unassigned.isNotEmpty()) {
        SettingsCells(1) {
            SettingsLinkRow(PhosphorIcons.Regular.PlusCircle, stringResource(R.string.keyboard_add_tool),
                onClick = { adding = true })
        }
        if (adding) AddToolSheet(available, selfHosted, palette, unassigned.isNotEmpty(),
            onDismiss = { adding = false },
            onCommand = { command ->
                adding = false
                save(layout.show(command))
            },
            onStyle = { adding = false; choosingStyle = true },
        )
    }
    wideOptions()
    FeedSectionHeader("Дополнительно", expanded = advanced, onToggle = { advanced = !advanced })
    val positionLabel: (KeyboardCommandPosition) -> String = { position ->
        when (position) {
            KeyboardCommandPosition.START -> left
            KeyboardCommandPosition.CENTER -> center
            KeyboardCommandPosition.END -> right
        }
    }
    if (choosingPosition) ProductChoiceSheet(
        title = positionTitle,
        selected = layout.position,
        options = KeyboardCommandPosition.entries,
        optionLabel = positionLabel,
        onSelected = { position ->
            if (position != layout.position) save(layout.copy(position = position))
        },
        onDismissRequest = { choosingPosition = false },
    )
    if (advanced) {
        SettingsCells(if (suggestionPosition == null) 5 else 6) { index ->
            if (index == 0) {
                toggle(stringResource(R.string.keyboard_commands_expanded), layout.expanded) {
                    save(layout.copy(expanded = it))
                }
            } else if (index == 1) {
                ToolbarChoiceRow(positionTitle, positionLabel(layout.position)) { choosingPosition = true }
            } else if (index == 2) {
                ToolbarChoiceRow(sideTitle, sideLabel(toolbar.birdOnLeft), enabled = sideEditable) {
                    choosingBirdSide = true
                }
            } else if (index == 4 && suggestionPosition != null) {
                SuggestionPositionSetting(suggestionPosition, onPosition)
            } else if (index == 3) {
                toggle(
                    title = stringResource(R.string.keyboard_auto_commands),
                    summary = stringResource(R.string.keyboard_auto_commands_summary),
                    checked = autoCommands, change = onAutoCommands,
                )
            } else {
                row("Поиск и кнопка громкости") { provider.openKeyboardPanelSettings(context) }
            }
        }
        if (customized) {
            SettingsCells(1, title = "Исходная раскладка") {
                SettingsLinkRow(PhosphorIcons.Regular.ArrowCounterClockwise, stringResource(R.string.keyboard_toolbar_reset),
                    onClick = { confirmReset = true })
            }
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
private fun ToolbarChoiceRow(title: String, value: String, enabled: Boolean = true, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.alpha(if (enabled) 1f else .38f).clickable(enabled = enabled, role = Role.Button, onClick = onClick)) {
        SettingsInfoRow(title = title) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(value, style = MaterialTheme.typography.bodyMedium, color = ink)
                Icon(PhosphorIcons.Regular.CaretRight, null, Modifier.size(ProductTokens.Size.ActiveIcon), tint = ink)
            }
        }
    }
}

@Composable
private fun keyboardHeaderWidth(): Int {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val width = LocalWindowInfo.current.containerSize.width
    val insets = WindowInsets.navigationBars.union(WindowInsets.captionBar).union(WindowInsets.displayCutout)
    val left = insets.getLeft(density, direction)
    val right = insets.getRight(density, direction)
    val gutter = KeyboardGeometry.centeredInset(width, left, right, LocalContext.current.resources)
    return width - (gutter ?: left) - (gutter ?: right)
}

@Composable
private fun ToolbarCaption(title: String, overflow: Boolean) {
    Text(
        if (overflow) stringResource(R.string.keyboard_command_preview_scroll, title) else title,
        modifier = Modifier.padding(horizontal = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
internal fun CommandRow(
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
    provider: EmbeddedVoiceProvider,
    items: List<KeyboardToolbarItem>,
    palette: Palette,
    birdOnLeft: Boolean,
    position: KeyboardCommandPosition,
    grid: CommandSlots,
    scroll: ScrollState,
    onMove: (Int, Int) -> Unit,
    onEdit: (KeyboardStyleShortcut) -> Unit,
) {
    val birdAtStart = birdOnLeft != (LocalLayoutDirection.current == LayoutDirection.Rtl)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(palette.background),
        shape = RoundedCornerShape(ProductTokens.Radius.Lg),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = COMMAND_EDGE_DP.dp).height(ProductTokens.Size.Row), verticalAlignment = Alignment.CenterVertically) {
            ToolbarPreviewEdge(provider, birdAtStart, palette.muted)
            BoxWithConstraints(Modifier.weight(1f).height(ProductTokens.Size.Row)
                .clipToBounds()) {
                val density = LocalDensity.current
                val slots = grid.inPreview(constraints.maxWidth)
                with(density) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = when (position) {
                        KeyboardCommandPosition.START -> Alignment.CenterStart
                        KeyboardCommandPosition.END -> Alignment.CenterEnd
                        KeyboardCommandPosition.CENTER -> Alignment.Center
                    }) {
                        PreviewCommands(items, palette, slots.viewport.toDp(), slots, scroll, onMove, onEdit)
                    }
                }
            }
            ToolbarPreviewEdge(provider, !birdAtStart, palette.muted)
        }
    }
}

@Composable
private fun ToolbarPreviewEdge(provider: EmbeddedVoiceProvider, showBird: Boolean, ink: Int) {
    if (showBird) {
        val context = LocalContext.current
        key(provider, context) {
            val bird = remember { provider.createBird(context) }
            AndroidView(
                factory = { bird.view },
                modifier = Modifier.size(COMMAND_ACTION_DP.dp, ProductTokens.Size.Row),
                update = { bird.render(VoicePhase.READY, ink) },
            )
        }
    } else {
        PreviewIcon(R.drawable.ic_keyboard_commands, Color(ink), COMMAND_ACTION_DP.dp)
    }
}

@Composable
private fun PreviewCommands(
    items: List<KeyboardToolbarItem>,
    palette: Palette,
    viewport: Dp,
    slots: CommandSlots,
    scroll: ScrollState,
    onMove: (Int, Int) -> Unit,
    onEdit: (KeyboardStyleShortcut) -> Unit,
) {
    val move by rememberUpdatedState(onMove)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    Row(Modifier.width(viewport).commandScrollHint(scroll, palette).drawWithCache {
        // Match the word strip's fading edge against the preview surface.
        val background = Color(palette.background)
        val fade = HEADER_SCROLL_FADE_DP.dp.toPx().coerceAtMost(size.width / 2)
        val brush = Brush.horizontalGradient(listOf(background, background.copy(alpha = 0f)), endX = fade)
        val edge = Size(fade, size.height)
        onDrawWithContent {
            drawContent()
            if (scroll.maxValue == 0 || fade == 0f) return@onDrawWithContent
            val start = scroll.value
            val end = scroll.maxValue - start
            val left = if (direction > 0) start else end
            val right = if (direction > 0) end else start
            if (left > 0) scale(minOf(1f, left / fade), 1f, Offset.Zero) { drawRect(brush, size = edge) }
            if (right > 0) scale(-1f, 1f) {
                scale(minOf(1f, right / fade), 1f, Offset.Zero) { drawRect(brush, size = edge) }
            }
        }
    }.horizontalScroll(scroll), horizontalArrangement = Arrangement.Center) {
        items.forEachIndexed { index, item -> key(item.key) {
            var dragging by remember { mutableStateOf(false) }
            var offset by remember { mutableFloatStateOf(0f) }
            val name = item.name(LocalContext.current)
            val click = if (item is KeyboardToolbarItem.Style) {
                val editLabel = stringResource(R.string.keyboard_shortcut_customize, name)
                Modifier.clickable(onClickLabel = editLabel) { onEdit(item.shortcut) }
            } else Modifier
            val width = with(LocalDensity.current) { slots.width(index).toDp() }
            PreviewIcon(item.icon, Color(item.ink(palette)), width,
                modifier = Modifier.zIndex(if (dragging) 1f else 0f)
                    .offset { IntOffset(offset.roundToInt(), 0) }
                    .background(if (dragging) Color(palette.key) else Color.Transparent, RoundedCornerShape(8.dp))
                    .then(click)
                    .semantics { contentDescription = name }
                    .pointerInput(item.key, index, items.size, direction, width) {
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
    width: Dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier.size(width, ProductTokens.Size.Row), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(ProductTokens.Size.KeyboardToolbarIcon), tint = tint)
    }
}
