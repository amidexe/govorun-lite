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
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.KeyboardContextualEdit
import ru.govorun.keyboard.editor.canUseTextTools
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
    if (rail) windows.dismissEdit()
    recordingBar.visibility = if (rail) VISIBLE else GONE
    val full = !floating && !compactMode
    val hasCommands = commandBar.hasCommands
    val history = editMode == KeyboardContextualEdit.UNDO || editMode == KeyboardContextualEdit.REDO
    val hasRestore = holdingRestore || localAction?.restore == true
    val toolsRequested = hasCommands && commandBar.mode.showTools(
        automatic = commandBar.automaticEnabled && (ime as? KeyboardService)?.canUseTextTools() == true,
        pending = commandBar.waitingForWords, shown = commandBar.visibility == VISIBLE,
    )
    val reserved = recovering || inlineAutofill.populated || localAction?.restore == false || swipeHint.text.isNotEmpty()
    val palette = buttonStyle?.first ?: Appearance.palette(context)
    val recover = recovering && !selection && !hasRestore
    val hasWords = suggestions.populated && !selection && !recovering
    val content = if (!full || rail) HeaderContent.INPUT else headerContent(
        manual = toolsRequested && commandBar.manuallyOpen, tools = toolsRequested,
        reserved = !recovering && reserved, words = hasWords,
        restore = !selection && (hasRestore || recover), editHistory = history,
        working = editMode == KeyboardContextualEdit.WORKING, toolBusy = toolsRequested && commandBar.showsProgress,
        improve = editMode == KeyboardContextualEdit.SELECTED || editMode == KeyboardContextualEdit.TYPED,
        paste = quickPasteEnabled && quickPasteOffer != null && !selection,
    )
    val showCommands = content == HeaderContent.TOOLS
    if (showCommands) commandBar.update(true, palette)
    commandBar.visibility = if (showCommands) VISIBLE else GONE
    windows.updateNotice(notice?.message, notice?.action)
    val showAutofill = !floating && !rail && !recovering && !showCommands && inlineAutofill.populated
    inlineAutofill.visibility = if (showAutofill) VISIBLE else GONE
    val showRestore = if (compactMode) compactRestore && !history else content == HeaderContent.RESTORE
    restoreButton.isEnabled = !holdingRestore
    restoreButton.visibility = if (expanded && showRestore) VISIBLE else GONE
    if (showRestore && !holdingRestore) restoreButton.contentDescription =
        localAction?.takeIf { it.restore }?.label ?: context.getString(R.string.keyboard_recover_text)
    val showEdit = if (full) content == HeaderContent.EDIT else !showRecordingControls && !showRestore
    compactEditButton.visibility = if (expanded && showEdit) VISIBLE else GONE
    val free = full && !rail && !showAutofill && !selection && content == HeaderContent.INPUT
    val showAlias = free && localAction?.restore == false
    aliasSuggestion.visibility = if (showAlias) VISIBLE else GONE
    // Keep an empty strip eligible for a swipe that supersedes a transient offer.
    updateCandidateVisibility(free && !showAlias)
    if (content == HeaderContent.PASTE || content == HeaderContent.EDIT && editMode == KeyboardContextualEdit.TYPED) {
        candidateStrip.visibility = INVISIBLE
    }
    quickPasteButton.bind(quickPasteOffer.takeIf { content == HeaderContent.PASTE }, palette)
    val panelAction = context.getString(when {
        compactMode -> R.string.keyboard_expand_action
        showCommands -> R.string.keyboard_close_commands
        else -> R.string.keyboard_commands
    })
    if (collapseButton.contentDescription != panelAction) {
        collapseButton.contentDescription = panelAction
        collapseButton.setImageResource(if (compactMode) R.drawable.ic_keyboard else R.drawable.ic_keyboard_commands)
    }
    collapseButton.visibility = if (expanded && (compactMode || full && hasCommands && !rail)) VISIBLE else GONE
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
    val voiceLabel = voiceCaption.text(phase, suppressedCaption, false, processingDelayMs = 400L.takeIf { full })
    val compactProcessing = compactMode && phase == VoicePhase.PROCESSING &&
        voiceLabel.isNotEmpty() && !recordingBar.dropAnimating
    bird.view.visibility = if (recordingBar.dropAnimating || compactProcessing) INVISIBLE else VISIBLE
    cancelButton.visibility = if (showRecordingControls) VISIBLE else GONE
    cancelButton.isEnabled = !cancelling
    val caption = if (compactMode) "" else voiceLabel
    compactProgress.visibility = if (compactProcessing) VISIBLE else GONE
    val showCaption = !compactMode && !showCommands && active && !cancelling
    val showIndicator = full && showCaption && caption.isNotEmpty() &&
        (phase == VoicePhase.LISTENING || phase == VoicePhase.PROCESSING)
    val showCompactEqualizer = compactMode && phase == VoicePhase.LISTENING && !suppressedCaption &&
        !recordingBar.dropAnimating
    recordingBar.setIndicator(phase.takeIf { showIndicator || showCompactEqualizer }, underBird = showCompactEqualizer)
    dictationButton.visibility = if (showCaption && !showIndicator) VISIBLE else GONE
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
        recordingBar.setIndicatorInk(ColorUtils.setAlphaComponent(p.muted, (Color.alpha(p.muted) * (1f - cue)).roundToInt()))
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


internal fun KeyboardHeader.updateCandidateVisibility(showRow: Boolean) {
    val hasPreview = showRow && !recovering && swipeHint.text.isNotEmpty()
    swipeHint.visibility = if (hasPreview) VISIBLE else INVISIBLE
    candidateStrip.visibility = when {
        !showRow -> GONE
        hasPreview -> INVISIBLE
        suggestions.populated -> VISIBLE
        else -> INVISIBLE
    }
    candidateScroll.visibility = candidateStrip.visibility
    candidatesContainer.visibility = candidateStrip.visibility
}
