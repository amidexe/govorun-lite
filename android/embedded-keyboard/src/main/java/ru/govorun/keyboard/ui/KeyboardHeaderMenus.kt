// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.*
import android.widget.*
import com.product.ui.ProductTextStyleItem
import ru.govorun.keyboard.KeyboardEditState
import ru.govorun.keyboard.KeyboardEditStyle
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.R

internal fun KeyboardHeader.showEditStyles(anchor: View, inTools: Boolean = false) {
    val state = tools.editState()
    if (active || recordingBar.dropAnimating || state == KeyboardEditState.WORKING) return
    val fromPanel = anchor === compactEditButton
    val recovery = if (fromPanel && compactMode) compactRecovery(state) else emptyList()
    val beside = compactMode && floatingVertical
    host.keyboardEditNetworkBlock?.let {
        panelMenu.showEdit(anchor, it, recovery, beside)
        return
    }
    tools.shortEditMinimum()?.let {
        showEditMinimum(it, anchor)
        return
    }
    val canEdit = state != KeyboardEditState.UNAVAILABLE && tools.defaultEditAvailable()
    if (state == KeyboardEditState.UNAVAILABLE) {
        panelMenu.showEdit(anchor, context.getText(R.string.keyboard_proofread_plain), recovery, beside)
        return
    }
    if (!canEdit) {
        val subscription = host.keyboardEditNeedsSubscription
        val message = when {
            subscription -> R.string.keyboard_edit_subscription_required
            tools.selfHostedEdits() -> R.string.keyboard_proofread_own_unavailable
            else -> R.string.keyboard_edit_unavailable
        }
        val label = if (subscription) R.string.keyboard_edit_about_subscription else R.string.keyboard_edit_open_settings
        val action = ProductTextStyleItem(context.getText(label), { host.openKeyboardEditAccess(context, subscription) })
        panelMenu.showEdit(anchor, context.getText(message), recovery + action, beside)
        return
    }
    val target = when {
        fromPanel -> tools.contextualRange() ?: return
        else -> tools.editorRange() ?: tools.selection()
    }
    val styles = host.keyboardEditStyles().filterNot { it.id == KeyboardEditStyle.DICTATION }
    val items = styles.distinctBy(KeyboardEditStyle::id).map { style ->
        ProductTextStyleItem(style.name, { commandBar.applyMenuStyle(style, target, inTools) })
    }
    panelMenu.showEdit(anchor, "", recovery + items, beside, title = null)
}

internal fun KeyboardHeader.compactRecovery(state: KeyboardEditState) = buildList {
    if (canRestore()) add(ProductTextStyleItem("Вернуть текст", ::runCompactRestore))
    if (state == KeyboardEditState.UNDO || state == KeyboardEditState.REDO) {
        val label = if (state == KeyboardEditState.UNDO) R.string.keyboard_proofread_undo else R.string.keyboard_proofread_redo
        add(ProductTextStyleItem(context.getText(label), tools.toggleEdit))
    }
}

internal fun KeyboardHeader.togglePanelMode() {
    if (recordingBar.dropAnimating) return
    commandBar.reset()
    compact()
    if (compactMode) setFloatingCollapsed(false)
}

internal fun KeyboardHeader.showPanelModeMenu(anchor: View): Boolean {
    if (recordingBar.dropAnimating) return false
    val current = when {
        !compactMode -> KeyboardPanelMode.FULL
        floatingDock.movable -> KeyboardPanelMode.FLOATING
        else -> KeyboardPanelMode.COMPACT
    }
    return panelMenu.show(anchor, current, beside = floatingVertical && compactMode)
}

internal fun KeyboardHeader.selectPanelMode(mode: KeyboardPanelMode) {
    if (recordingBar.dropAnimating) return
    if (mode == KeyboardPanelMode.FULL) {
        if (compactMode) togglePanelMode()
    } else {
        val movable = mode == KeyboardPanelMode.FLOATING
        if (!movable && floatingDock.movable) floatingDock.rememberNearestBottomSlot()
        if (!compactMode || movable != floatingDock.movable) changeCompactDock(movable)
        if (!compactMode) {
            commandBar.reset()
            compact()
        }
        if (movable) setFloatingCollapsed(false)
    }
}
