// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.*
import android.widget.*
import ru.govorun.keyboard.editor.KeyboardLocalAction
import ru.govorun.keyboard.DictationTrigger
import ru.govorun.keyboard.KeyboardHeader
import ru.govorun.keyboard.VoicePhase

internal fun KeyboardHeader.beginHeldRecording(trigger: DictationTrigger) {
    heldRecording = true
    recordingReleasePending = false
    startingHold = true
    try { holdStart(trigger) } finally { startingHold = false }
}

internal fun KeyboardHeader.finishRecording(improve: Boolean = false) {
    recordingReleasePending = true
    holdStop(improve)
}

internal fun KeyboardHeader.canHold() = voiceAvailable && (phase == VoicePhase.READY || phase == VoicePhase.ERROR)

internal fun KeyboardHeader.canSwipeDictation() = canHold() || swipeWhileFinishing

internal fun KeyboardHeader.canRestore() = compactMode && (localAction?.restore == true || recovering && voiceAvailable) && !active

internal fun KeyboardHeader.runCompactRestore() {
    val action = localAction?.takeIf { it.restore }
    if (action == null) restore() else action.run()
}

internal fun KeyboardHeader.setLocalAction(action: KeyboardLocalAction?) {
    if (localAction === action) return
    localAction = action
    val alias = action?.takeUnless { it.restore }
    aliasSuggestion.text = alias?.preview.orEmpty()
    aliasSuggestion.contentDescription = alias?.label
    // refreshBar binds the edit mode and the words next. Render them together.
}

internal fun KeyboardHeader.primaryAction() {
    if (floatingDock.collapsed) setFloatingCollapsed(false)
    else if (canHold() || (canConfirm() && !heldRecording)) microphoneAction()
}

internal fun KeyboardHeader.floatingCanCollapse() = floatingDock.movable && floatingDock.autoCollapse && !floatingDock.collapsed &&
    !floatingDock.touching && !keepFloatingOpen && !windows.visible

internal fun KeyboardHeader.scheduleFloatingCollapse() {
    timer.removeCallbacks(collapseFloating)
    if (floatingCanCollapse() && isAttachedToWindow) timer.postDelayed(collapseFloating, 4_000L)
}

internal fun KeyboardHeader.setFloatingCollapsed(collapsed: Boolean) {
    if (!floatingDock.setCollapsed(collapsed)) return
    updateVoiceControls()
    scheduleFloatingCollapse()
}

internal fun KeyboardHeader.canConfirm() = phase == VoicePhase.LISTENING || phase == VoicePhase.CONNECTING

internal fun KeyboardHeader.setBirdPressed(pressed: Boolean) {
    microphone.isPressed = pressed
    bird.view.isPressed = pressed
}

internal fun KeyboardHeader.volumeHoldAvailable(): Boolean =
    ime?.isInputViewShown == true && isShown && !microphone.isPressed && canHold()

internal fun KeyboardHeader.prepareVolumeRecording() {
    if (canStartVolumeHold()) prepareVoice()
}

internal fun KeyboardHeader.discardPreparedVolumeRecording() {
    if (!microphone.isPressed) discardPreparedVoice()
}

internal fun KeyboardHeader.beginVolumeRecording(): (() -> Unit)? {
    if (!canStartVolumeHold()) return null
    if (!compactMode && host.compactKeyboardOnVolumeHold()) compact()
    beginHeldRecording(DictationTrigger.VOLUME_HOLD)
    if (!canConfirm()) return null
    val token = Any()
    volumeHold = token
    return {
        if (volumeHold === token) {
            volumeHold = null
            finishRecording()
            updateVoiceControls()
        }
    }
}
