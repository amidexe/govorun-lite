// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.text.TextUtils
import android.view.*
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import android.widget.*
import androidx.core.graphics.ColorUtils
import com.product.ui.ProductNotice
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.KeyboardContextualEdit
import ru.govorun.keyboard.*
import ru.govorun.keyboard.KeyboardHeader.CompactDrop
import ru.govorun.keyboard.R

internal fun KeyboardHeader.updateVoiceControls() {
    val rail = active || recordingBar.dropAnimating
    val showRecordingControls = rail &&
        (phase != VoicePhase.PROCESSING || recordingBar.cancelAnimating)
    val selection = hasTextSelection()
    val compactRestore = !rail && !selection && canRestore()
    if (floatingDock.movable) {
        val busy = rail || tools.editState() == KeyboardEditState.WORKING
        val newAction = (selection && !floatingSelection) || (compactRestore && !floatingRestore)
        floatingSelection = selection
        floatingRestore = compactRestore
        if (busy || newAction) floatingDock.setCollapsed(false)
        if (busy != keepFloatingOpen || newAction) {
            keepFloatingOpen = busy
            scheduleFloatingCollapse()
        }
    }
    val expanded = !floatingDock.collapsed
    if (rail) panelMenu.dismissEdit()
    recordingBar.visibility = if (rail) VISIBLE else GONE
    val full = !floating && !compactMode
    val hasCommands = commandBar.hasCommands
    val showCommands = full && commandBar.open && hasCommands
    noticeWindow.update(noticeMessage) {
        val colors = buttonStyle?.first ?: Appearance.palette(context)
        ProductNotice.Style(colors.special, colors.text, KeyboardTypography.interfaceTypeface(context))
    }
    val showAutofill = !floating && !rail && !recovering && !showCommands && inlineAutofill.populated
    inlineAutofill.visibility = if (showAutofill) VISIBLE else GONE
    val showLocalAction = !floating && !rail && !showAutofill && !showCommands
    val showSelectedEdit = showLocalAction && selection
    val hasEditHistory = editMode == KeyboardContextualEdit.UNDO || editMode == KeyboardContextualEdit.REDO
    val showRestore = if (compactMode) compactRestore && !hasEditHistory else showLocalAction && !showSelectedEdit && localAction?.restore == true
    val showAlias = showLocalAction && !showSelectedEdit && full && localAction?.restore == false
    aliasSuggestion.visibility = if (showAlias) VISIBLE else GONE
    restoreButton.visibility = if (expanded && showRestore) VISIBLE else GONE
    if (showRestore) restoreButton.contentDescription = localAction?.takeIf { it.restore }?.label ?: "Вернуть текст"
    val showContextualEdit = !full || editMode != KeyboardContextualEdit.NONE
    val showEdit = showContextualEdit && expanded && !showRecordingControls && !showRestore && (!showCommands || hasEditHistory)
    compactEditButton.visibility = if (showEdit) VISIBLE else GONE
    commandBar.visibility = if (showCommands) VISIBLE else GONE
    buttonStyle?.first?.let { commandBar.update(full && !rail, it) }
    candidateStrip.visibility = when {
        !full || rail || showAutofill || showCommands || showAlias || showRestore || showSelectedEdit -> GONE
        suggestions.populated -> VISIBLE
        else -> INVISIBLE
    }
    candidateScroll.visibility = candidateStrip.visibility
    candidatesContainer.visibility = candidateStrip.visibility
    quickPasteButton.bind(visibleQuickPasteOffer,
        palette = buttonStyle?.first ?: Appearance.palette(context))
    val panelAction = context.getString(when {
        compactMode -> R.string.keyboard_expand_action
        showCommands -> R.string.keyboard_close_commands
        else -> R.string.keyboard_commands
    })
    if (collapseButton.contentDescription != panelAction) {
        collapseButton.contentDescription = panelAction
        collapseButton.setImageResource(if (compactMode) R.drawable.ic_keyboard else R.drawable.ic_keyboard_tools)
    }
    collapseButton.visibility = if (expanded && (compactMode || full && hasCommands)) VISIBLE else GONE
    deleteButton.visibility = if (expanded && compactMode) VISIBLE else GONE
    editorActionButton.visibility = if (expanded && compactMode) VISIBLE else GONE
    editorActionButton.isEnabled = !active || canConfirm()
    deleteButton.isEnabled = editorActionButton.isEnabled
    deleteButton.alpha = if (deleteButton.isEnabled) 1f else .38f
    editorActionButton.alpha = if (editorActionButton.isEnabled) 1f else .38f
    val holding = (heldRecording || (touchHold && press.dragging)) && canConfirm() && !recordingBar.cancelAnimating
    microphone.visibility = if ((!rail || canConfirm() || swipeWhileFinishing) && !recordingBar.dropAnimating) VISIBLE else INVISIBLE
    val cancelling = recordingBar.cancelAnimating
    val waitingToStart = phase == VoicePhase.CONNECTING
    val suppressedCaption = cancelling || canConfirm() && recordingReleasePending
    val voiceLabel = voiceCaption.text(phase, suppressedCaption, false)
    val compactProcessing = compactMode && phase == VoicePhase.PROCESSING &&
        voiceLabel.isNotEmpty() && !recordingBar.dropAnimating
    bird.view.visibility = if (recordingBar.dropAnimating || compactProcessing) INVISIBLE else VISIBLE
    cancelButton.visibility = if (showRecordingControls) VISIBLE else GONE
    cancelButton.isEnabled = !cancelling
    val caption = if (compactMode) "" else voiceLabel
    compactProgress.visibility = if (compactProcessing) VISIBLE else GONE
    dictationButton.visibility = if (!compactMode && !showCommands && active && !cancelling) VISIBLE else GONE
    if (!TextUtils.equals(dictationButton.text, caption)) dictationButton.text = caption
    if (!holding && !recordingBar.dropAnimating && voiceTouchOwner == null) returnBird()
    updateCancelCue()
    elevation = if (rail) u else 0f
    compactPanel.updateVisibility()
    if (floating) {
        if (rail) floatingDock.cancelMove()
        elevation = 4 * u
    }
    updateMicrophoneDescription()
    val microphoneStatus = if (waitingToStart) voiceLabel.ifEmpty { null } else voiceStatus
    microphone.setLiveVoiceStatus(microphoneStatus.takeIf { phase != VoicePhase.PROCESSING && microphone.visibility == VISIBLE })
    compactProgress.setLiveVoiceStatus(voiceStatus.takeIf { compactProcessing })
    cancelButton.setLiveVoiceStatus(voiceStatus.takeIf { phase == VoicePhase.PROCESSING && cancelButton.isShown })
    if (pendingStylingFailure && !active && !recordingBar.dropAnimating) {
        pendingStylingFailure = false
        signalDictationStylingFailure()
    }
}

internal fun KeyboardHeader.updateCancelCue() {
    val distance = cancelDragDistance().coerceAtLeast(1f)
    val drag = if (recordingBar.cancelAnimating) 1f else RecordingMotion.towardCancel(bird.view.translationX, swipeFromLeft) /
        distance
    val compactGesture = panelGesturesOnDown && dockedCompact && !floating && touchHold && canConfirm()
    val cue = if (!compactGesture || recordingBar.cancelAnimating) RecordingMotion.cancelCue(drag)
        else if (compactDrop == CompactDrop.DISCARD) 1f else 0f
    val ink = ColorUtils.setAlphaComponent(captionInk, (Color.alpha(captionInk) * (1f - cue)).roundToInt())
    if (dictationButton.currentTextColor != ink) dictationButton.setTextColor(ink)
    buttonStyle?.first?.let { p ->
        val color = Appearance.mix(p.muted, captionInk, cue)
        if (cancelButton.imageTintList?.defaultColor != color) cancelButton.imageTintList = ColorStateList.valueOf(color)
    }
}

internal fun KeyboardHeader.setFloatingDock(enabled: Boolean, movable: Boolean, shortBottom: Boolean): Boolean {
    val newPlacement = floatingDock.configure(movable, shortBottom)
    if (floating == enabled && !newPlacement) return false
    floating = enabled
    if (enabled) voiceCaption.detach()
    buttonStyle = null
    floatingPalette = null
    if (!enabled) floatingDock.detach()
    if (!movable) {
        timer.removeCallbacks(collapseFloating)
        keepFloatingOpen = false
        floatingSelection = false
        floatingRestore = false
    }
    expandDown = null
    requestLayout()
    return true
}

internal fun KeyboardHeader.placeFloatingDock() { if (floating) floatingDock.place(floatingVertical) }

internal fun KeyboardHeader.drawFloatingDockPreview(canvas: Canvas) { if (floating) floatingDock.drawPreview(canvas) }
