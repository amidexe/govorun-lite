// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.*
import android.widget.*
import com.product.ui.ProductTextStyleItem
import ru.govorun.keyboard.KeyboardEditState
import ru.govorun.keyboard.KeyboardEditStyle
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.R

internal fun KeyboardHeader.showEditStyles(anchor: View, inTools: Boolean = false, wholeField: Boolean = false) {
    val state = tools.editState()
    if (active || recordingBar.dropAnimating || state == KeyboardEditState.WORKING) return
    val fromPanel = anchor === compactEditButton
    val recovery = if (fromPanel && compactMode) compactRecovery(state) else emptyList()
    val beside = compactMode && floatingVertical
    host.keyboardEditNetworkNotice(context)?.let { notice ->
        windows.showEdit(anchor, notice.label, recovery, beside, onSubtitleClick = notice.action)
        return
    }
    if (!wholeField) tools.shortEditMinimum()?.let {
        showEditMinimum(it)
        return
    }
    val canEdit = state != KeyboardEditState.UNAVAILABLE && tools.defaultEditAvailable()
    if (state == KeyboardEditState.UNAVAILABLE) {
        windows.showEdit(anchor, context.getText(R.string.keyboard_proofread_plain), recovery, beside)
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
        windows.showEdit(anchor, context.getText(message), recovery + action, beside)
        return
    }
    val target = when {
        fromPanel -> tools.contextualRange() ?: return
        else -> tools.editorRange() ?: tools.selection()
    }
    val styles = host.keyboardEditStyles().filterNot { it.id == KeyboardEditStyle.DICTATION }
    if (styles.isEmpty()) return
    val highlight = tools.previewStyle(target ?: return, wholeField) ?: return
    val items = styles.distinctBy(KeyboardEditStyle::id).map { style ->
        ProductTextStyleItem(style.name, {
            if (highlight.isCurrent()) commandBar.applyMenuStyle(style, highlight.range, inTools)
            else showNotice(context.getString(R.string.keyboard_proofread_changed))
            if (tools.editState() != KeyboardEditState.WORKING) highlight.finish()
        })
    }
    val commands = recovery.map { item ->
        item.copy(action = { if (highlight.finish()) item.action() })
    }
    val shown = windows.showEdit(anchor, "", commands + items, beside, title = null,
        onCancel = { highlight.finish() })
    if (!shown) highlight.finish()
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
    return windows.show(anchor, current, beside = floatingVertical && compactMode)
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
