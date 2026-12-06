// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.view.*
import android.view.View.MeasureSpec
import android.view.View.VISIBLE
import android.widget.*
import androidx.core.graphics.ColorUtils
import com.product.ui.improvementIconInk
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.KeyboardContextualEdit
import ru.govorun.keyboard.editor.compactEditorAction
import ru.govorun.keyboard.editor.keyboardTextEditIcon
import ru.govorun.keyboard.*
import ru.govorun.keyboard.R

internal fun KeyboardHeader.layoutHeaderChildren(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    if (floating) {
        layoutCompactControls(0, if (floatingVertical) width else height, floatingVertical)
        return
    }
    fun place(view: View, x: Float, y: Float = if (compactMode) compactRowTop() / u else 0f) {
        val base = (x * u).roundToInt()
        val left = if (birdOnLeft) width - base - view.measuredWidth else base
        val top = (y * u).roundToInt()
        view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
    }
    val widthUnits = width / u
    val middle = compactEdge + birdSlot + headerActionWidth
    if (compactMode) {
        layoutCompactControls(compactRowTop(), rowHeight)
    } else {
        place(bird.view, birdX(widthUnits), (height - bird.view.measuredHeight) / (2f * u))
        place(microphone, birdX(widthUnits))
        place(recordingBar, 0f, 0f)
        place(cancelButton, compactEdge + birdSlot)
        place(collapseButton, compactEdge)
        place(compactEdit.view, compactEdge + birdSlot)
        place(dictationButton, middle)
        place(restoreButton, compactEdge + birdSlot)
        recordingBar.setOrigin(bird.view.left + bird.view.width / 2f, cancelButton.left + cancelButton.width / 2f,
            bird.view.top + bird.view.height / 2f)
        recordingBar.setLightBounds(0, rowHeight, 0f, extendHalo = true)
    }
    place(quickPasteButton, birdX(widthUnits) - quickPasteButton.measuredWidth / u)
    place(candidateStrip, middle)
    place(commandBar, middle)
    place(aliasSuggestion, middle)
    place(inlineAutofill, middle, if (compactMode) compactTop() / u else 0f)
}

private fun KeyboardHeader.layoutCompactControls(top: Int, row: Int, vertical: Boolean = false) {
    val length = if (vertical) height else width
    val slots = floatingSlotCount
    fun place(view: View, slot: Int) {
        val index = if (vertical) slots - 1 - slot else slot
        val center = length * (2 * index + 1) / slots
        val left = ((if (vertical) row else center) - view.measuredWidth) / 2
        val y = top + ((if (vertical) center else row) - view.measuredHeight) / 2
        view.layout(left, y, left + view.measuredWidth, y + view.measuredHeight)
    }
    recordingBar.layout(0, 0, width, height)
    val birdIndex = if (floatingDock.collapsed) 0 else 2
    place(deleteButton, 3)
    place(collapseButton, 0)
    place(cancelButton, 1)
    place(bird.view, birdIndex)
    place(microphone, birdIndex)
    val progressSize = (24 * u).roundToInt()
    val progressSpec = MeasureSpec.makeMeasureSpec(progressSize, MeasureSpec.EXACTLY)
    compactProgress.measure(progressSpec, progressSpec)
    place(compactProgress, birdIndex)
    place(restoreButton, 1)
    place(compactEdit.view, 1)
    place(editorActionButton, slots - 1)
    val cancel = if (vertical) cancelButton.top + cancelButton.height / 2f else cancelButton.left + cancelButton.width / 2f
    val origin = if (vertical) bird.view.top + bird.view.height / 2f else bird.view.left + bird.view.width / 2f
    recordingBar.setOrigin(origin, cancel, top + row / 2f)
    recordingBar.setLightBounds(top, row, if (floating || canHideImeStrip) row / 2f else 0f, vertical = vertical)
    if (dockedCompact) compactPanel.layout(top)
}

/** The microphone doubles as the existing drag handle. Other controls keep the pointer stream. */
internal fun KeyboardHeader.isFloatingControlAt(x: Float, y: Float): Boolean =
    listOf(collapseButton, deleteButton, editorActionButton, compactEditButton, restoreButton, cancelButton).any {
        it.visibility == VISIBLE && x >= it.x && x < it.x + it.width && y >= it.y && y < it.y + it.height
    }

internal fun KeyboardHeader.acceptsSwipeOrigin(x: Float, y: Float): Boolean =
    !compactMode && !active && !overInlineAutofill(x, y) && x >= 0 && x < width && y >= 0 && y < height &&
        !(x >= collapseButton.left && x < collapseButton.right && y >= collapseButton.top && y < collapseButton.bottom) &&
        !((commandBar.visibility == VISIBLE || candidateStrip.visibility == VISIBLE) &&
            x >= candidateStrip.left && x < candidateStrip.right) &&
        !(aliasSuggestion.visibility == VISIBLE && x >= aliasSuggestion.left && x < aliasSuggestion.right) &&
        !(quickPasteButton.visibility == VISIBLE && x >= quickPasteButton.left && x < quickPasteButton.right) &&
        !(restoreButton.visibility == VISIBLE && x >= restoreButton.left && x < restoreButton.right) &&
        !(x >= microphone.left && x < microphone.right && y >= microphone.top && y < microphone.bottom)

internal fun KeyboardHeader.overInlineAutofill(x: Float, y: Float) = inlineAutofill.visibility == VISIBLE &&
    x >= inlineAutofill.left && x < inlineAutofill.right && y >= inlineAutofill.top && y < inlineAutofill.bottom

internal fun KeyboardHeader.renderPanel(p: Palette,words: List<String>,status: String,phase: VoicePhase,blocked: Boolean,recovery: Boolean,compact: Boolean,alternateSpelling: String?=null,recommendation: String?=null,swipeWhileFinishing: Boolean=false, gestureAlternatives: List<String> = emptyList(), dictionaryWord: String? = null, showAddWord: Boolean = false) {
    if (compactPanel.mode(compact)) { buttonStyle = null; requestLayout(); (parent as? View)?.requestApplyInsets() }
    val gradientEnd = keyboardTheme(context)?.gradientEnd(p.background)
    val prefs = Appearance.prefs(context)
    val toolbarTint = keyboardToolbarTint(p, prefs.getBoolean("borders", true))
    val panelColor = ColorUtils.compositeColors(toolbarTint, p.background)
    if (!compact && !floating) {
        val toolbarColor = if (gradientEnd != null) toolbarTint else panelColor
        if ((background as? ColorDrawable)?.color != toolbarColor) setBackgroundColor(toolbarColor)
    }
    val geometryChanged = compactMode != compact || this.phase != phase || recovering != recovery
    val previousBirdSide = birdOnLeft
    voiceStatus = voiceAccessibilityStatus(this.phase, phase, status, voiceStatus)
    this.phase=phase;compactMode=compact;recovering=recovery
    val haze = prefs.recordingHaze()
    val showWave = haze != RecordingHaze.OFF && (canConfirm() || !compactMode && phase == VoicePhase.PROCESSING)
    val dock = p.copy(accent = panelColor, onAccent = p.text)
    val dockGradientEnd = gradientEnd?.let { ColorUtils.compositeColors(toolbarTint, it) }
    panelMenu.setColors(p, panelColor, dockGradientEnd)
    this.swipeWhileFinishing = !blocked && phase == VoicePhase.PROCESSING && swipeWhileFinishing
    voiceAvailable = !blocked && phase != VoicePhase.PROCESSING
    if (!canConfirm()) {
        volumeHold = null
        recordingReleasePending = false
        if (!startingHold) heldRecording = false
    }
    active = phase == VoicePhase.CONNECTING || phase == VoicePhase.LISTENING || phase == VoicePhase.PROCESSING
    val iconColor = p.muted
    val compactInk = if (!compact || androidx.core.graphics.ColorUtils.calculateContrast(iconColor, dock.accent) >= 3) iconColor else dock.onAccent
    updatePanelStyling(compactInk)
    if (phase == VoicePhase.PROCESSING && compactMode) {
        compactProgress.indeterminateTintList = ColorStateList.valueOf(compactInk)
    }
    KeyboardIcons.tintHeaderButton(collapseButton, compactInk)
    KeyboardIcons.tintHeaderButton(cancelButton, compactInk)
    KeyboardIcons.tintHeaderButton(editorActionButton, compactInk)
    inlineAutofill.tintDismissButton(p)
    val action = compactEditorAction(ime?.currentInputEditorInfo, insertingCompactLineBreak)
    if (editorAction != action) {
        editorAction = action
        editorActionButton.setImageResource(action.icon)
        editorActionButton.contentDescription = action.label
    }
    KeyboardIcons.tintHeaderButton(restoreButton, if (compact || floating) compactInk else iconColor)
    dictationButton.typeface = KeyboardTypography.interfaceTypeface(context)
    captionInk = if (compact || floating) dock.onAccent else if (canConfirm() || !active) p.text else p.muted
    if (buttonStyle != (p to compact)) {
        buttonStyle = p to compact
        aliasSuggestion.setTextColor(p.text)
        aliasSuggestion.compoundDrawableTintList = ColorStateList.valueOf(p.muted)
        aliasSuggestion.background = RippleDrawable(ColorStateList.valueOf(p.pressed), null,
            Appearance.background(Color.WHITE, 0f))
        dictationButton.background = null
    }
    KeyboardIcons.tintHeaderButton(deleteButton, compactInk)
    if (!compact || phase == VoicePhase.PROCESSING || recordingBar.cancelAnimating) {
        deleteGesture.cancel(deleteButton)
        enterGesture.cancel(editorActionButton)
    }
    val surface = keyboardRecordingSurface(p.background, gradientEnd, captionInk, toolbarTint)
    val birdSurface = recordingBar.setLight(showWave,
        KeyboardRecordingLight.Style(p.accent, surface, captionInk, compactInk, haze),
        listening = phase == VoicePhase.LISTENING)
    bird.render(phase, compactInk, birdSurface, p.accent.takeIf { haze != RecordingHaze.OFF },
        automatic = !blocked && tools.displayedDictationStyling() == true)
    recordingBar.render(phase)
    bird.view.alpha = if (blocked) 0.38f else 1f
    suggestions.render(words, alternateSpelling, gestureAlternatives, recommendation, recovery,
        active || compact || editMode == KeyboardContextualEdit.SELECTED, p, u, dictionaryWord, showAddWord)
    updateVoiceControls()
    if (floating) {
        dictationButton.background = null
        val style = dock to dockGradientEnd
        if (style != floatingPalette) {
            background = keyboardThemeBackground(dock.accent, dockGradientEnd, DOCKED_COMPACT_HEIGHT_DP * u / 2)
            floatingPalette = style
        }
    } else compactPanel.decorate(dock, dockGradientEnd)
    if (geometryChanged || previousBirdSide != birdOnLeft) requestLayout()
    invalidate()
}

internal fun KeyboardHeader.updateMicrophoneDescription() {
    val description = when {
        floatingDock.collapsed -> "Развернуть плавающую панель"
        phase == VoicePhase.PROCESSING -> "Говорун обрабатывает запись"
        !voiceAvailable -> "Диктовка недоступна в этом поле"
        active && heldRecording && !floating -> "Удержание записи; отведите в сторону для отмены"
        canConfirm() -> "Говорун: завершить диктовку и вставить текст"
        compactMode && recovering -> "Начать новую диктовку"
        floating -> "Говорун: начать диктовку"
        else -> "Говорун: начать диктовку; удерживайте для записи до отпускания"
    }
    microphone.contentDescription = if (!compactMode && !active && canSwipeLayout && Appearance.prefs(context).keyboardPanelGesturesEnabled()) {
        "$description. Свайп вниз по верхней панели сворачивает клавиатуру"
    } else description
}

private fun KeyboardHeader.updatePanelStyling(ink: Int) {
    val mode = editMode
    compactEdit.render(enabled = !active && mode != KeyboardContextualEdit.NONE && mode != KeyboardContextualEdit.WORKING,
        busy = mode == KeyboardContextualEdit.WORKING, history = mode,
        readyIcon = keyboardTextEditIcon(tools.selfHostedEdits()),
        labelOverride = context.getString(if (mode == KeyboardContextualEdit.SELECTED)
            R.string.keyboard_edit_selected_action else R.string.keyboard_improve))
    KeyboardIcons.tintHeaderButton(compactEditButton, ink)
}
