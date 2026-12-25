// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.*
import android.view.View.VISIBLE
import android.widget.*
import ru.govorun.keyboard.editor.signalKeyboardFailure
import ru.govorun.keyboard.KeyboardHeader

internal fun KeyboardHeader.resetTools(preserveAutomatic: Boolean = false) {
    windows.dismiss()
    if (!preserveAutomatic || commandBar.manuallyOpen) commandBar.reset()
}

internal fun KeyboardHeader.disposeTools() {
    pendingStylingFailure = false
    timer.removeCallbacks(clearNotice)
    notice = null
    commandBar.close()
}

internal fun KeyboardHeader.showNotice(message: String, action: (() -> Unit)? = null) {
    val onClick = action?.let {
        {
            timer.removeCallbacks(clearNotice)
            clearNotice.run()
            it()
        }
    }
    notice = KeyboardHeader.Notice(message, onClick)
    updateVoiceControls()
    timer.removeCallbacks(clearNotice)
    timer.postDelayed(clearNotice, windows.noticeTimeout(actionable = action != null))
}

internal fun KeyboardHeader.showDictationStyleFailure() {
    when {
        active || recordingBar.dropAnimating -> pendingStylingFailure = true
        bird.view.isShown -> signalBirdFailure()
    }
}

internal fun KeyboardHeader.signalBirdFailure() {
    stopBirdReturn()
    birdFailure?.cancel()
    moveBird(0f)
    birdFailure = bird.view.signalKeyboardFailure()
}

internal fun KeyboardHeader.signalEditFailure() = when {
    compactEdit.view.isShown -> compactEdit.signalFailure()
    else -> commandBar.signalEditFailure()
}

internal fun KeyboardHeader.birdX(widthUnits: Float): Float = widthUnits - birdSlot - compactEdge

internal fun KeyboardHeader.compactTop() = if (compactPanel.active) 0 else ((parent as? View)?.paddingBottom ?: 0) / 2

internal fun KeyboardHeader.compactRowTop() = compactTop() + if (inlineAutofill.visibility == VISIBLE) rowHeight else 0
