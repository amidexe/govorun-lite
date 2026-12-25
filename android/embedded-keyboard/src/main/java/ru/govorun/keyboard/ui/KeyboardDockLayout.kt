// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.*
import android.os.*
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.editor.resize
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.HardwareKeyboardMode
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardService

internal fun KeyboardService.hardwareKeyboardMode(): HardwareKeyboardMode {
    val config = resources.configuration
    if (config.keyboard != android.content.res.Configuration.KEYBOARD_QWERTY ||
        config.hardKeyboardHidden != android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    ) return HardwareKeyboardMode.SYSTEM
    return HardwareKeyboardMode.read(Appearance.prefs(this))
}

internal fun KeyboardService.landscapeOpensCompact(): Boolean? =
    if (KeyboardGeometry.landscape(resources)) KeyboardPreferences.compactInLandscape(Appearance.prefs(this))
    else null

internal fun KeyboardService.changeCompactDock(movable: Boolean) {
    if (KeyboardGeometry.landscape(resources)) {
        Appearance.prefs(this).edit().putBoolean(LANDSCAPE_DOCK_FLOATING, movable).apply()
    } else {
        portraitDockFloating = movable
    }
    if (surface.compact) refreshBar()
}

internal fun SharedPreferences.landscapeDockMovable(): Boolean =
    getBoolean(LANDSCAPE_DOCK_FLOATING, getBoolean(FLOATING_LANDSCAPE_DOCK, true))

internal fun landscapePanelMode(compact: Boolean, movable: Boolean): KeyboardPanelMode = when {
    !compact -> KeyboardPanelMode.FULL
    movable -> KeyboardPanelMode.FLOATING
    else -> KeyboardPanelMode.COMPACT
}

internal fun KeyboardService.compactDockIsMovable(landscape: Boolean): Boolean {
    if (landscape) portraitDockFloating = false
    return surface.compact && if (landscape) Appearance.prefs(this).landscapeDockMovable() else portraitDockFloating
}

internal fun KeyboardService.onHardwareKeyboardModeChanged() {
    refreshKeyboardSettings()
    if (!isShowInputRequested) return
    if (onEvaluateInputViewShown()) updateInputViewShown() else requestHideSelf(0)
}

internal fun KeyboardService.refreshKeyboardLayout(): Boolean {
    val compact = keyboardLayout.onPreferencesChanged(
        currentInputEditorInfo, surface.compact, hardwareKeyboardMode(), landscapeOpensCompact(),
    )
    if (compact == surface.compact) return false
    surface.compact = compact
    surface.emoji = false
    return true
}

internal fun KeyboardService.applyPanelSettings() {
    waitingForInitialSettings = false
    if (!surfaceInitialized) return
    if (headerInitialized) header.commandBar.settleOpening()
    val layoutChanged = refreshKeyboardLayout()
    // The host can deliver edit availability after the editor has already opened.
    if (visible && !editing.hasManualInput) updateParagraphAction()
    if (layoutChanged) resize() else refreshBar()
    scheduleTypedRefresh()
}

internal fun KeyboardService.clearInlineAutofill() {
    if (headerInitialized) header.inlineAutofill.show(emptyList())
}
