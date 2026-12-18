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

internal const val HEADER_SCROLL_FADE_DP = 12

internal fun KeyboardHeader.measureToolbarActions(available: Int, control: Int) {
    quickPasteButton.updateSlotAvailability(!compactMode)
    val height = MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY)
    val colors = windows.colors
    fun measure(button: KeyboardHeaderButton, stringId: Int, preview: String? = null) {
        var label: String? = null
        var width = if (compactMode) control else minOf(control, available)
        if (!compactMode && button.visibility == VISIBLE && colors != null) {
            val text = preview?.takeIf { button.labelWidth(it, colors) <= available } ?: context.getString(stringId)
            val wanted = button.labelWidth(text, colors)
            // Undo and redo alternate under the same finger.
            val paired = when (stringId) {
                R.string.keyboard_action_undo -> R.string.keyboard_action_redo
                R.string.keyboard_action_redo -> R.string.keyboard_action_undo
                else -> null
            }
            val total = paired?.let { maxOf(wanted, button.labelWidth(context.getString(it), colors)) } ?: wanted
            if (total <= available && button.labelFitsHeight(rowHeight)) {
                label = text
                width = total
            }
        }
        button.setCaption(label)
        button.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), height)
    }
    measure(quickPasteButton, R.string.keyboard_clipboard_insert, pastePreview)
    measure(restoreButton, R.string.keyboard_recover_text)
    measure(compactEditButton, when (editMode) {
        KeyboardContextualEdit.UNDO -> R.string.keyboard_action_undo
        KeyboardContextualEdit.REDO -> R.string.keyboard_action_redo
        KeyboardContextualEdit.WORKING -> R.string.keyboard_improve_busy
        else -> R.string.keyboard_action_improve
    })
}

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
    val middle = compactEdge + birdSlot
    if (compactMode) {
        layoutCompactControls(compactRowTop(), rowHeight)
    } else {
        place(bird.view, birdX(widthUnits), (height - bird.view.measuredHeight) / (2f * u))
        place(microphone, birdX(widthUnits))
        place(recordingBar, 0f, 0f)
        place(cancelButton, compactEdge)
        place(collapseButton, compactEdge)
        fun center(view: View) = place(view, (width - view.measuredWidth) / (2f * u))
        center(compactEditButton)
        center(quickPasteButton)
        place(dictationButton, middle)
        center(restoreButton)
        val inputCenter = if (birdOnLeft) bird.view.right + actionSlot * u / 2 else bird.view.left - actionSlot * u / 2
        recordingBar.setOrigin(bird.view.left + bird.view.width / 2f, cancelButton.left + cancelButton.width / 2f,
            bird.view.top + bird.view.height / 2f, inputCenter)
        recordingBar.setLightBounds(0, rowHeight, 0f, extendHalo = true)
    }
    place(candidateStrip, middle)
    place(swipeHint, middle)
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
    val progressSize = (com.product.ui.ProductTokens.Size.KeyboardToolbarIcon.value * u).roundToInt()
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

internal fun KeyboardHeader.acceptsSwipeOrigin(x: Float, y: Float): Boolean {
    if (compactMode || active || x < 0 || x >= width || y < 0 || y >= height || overInlineAutofill(x, y)) return false
    // Let strokes just above a corner letter reach it, even below a toolbar icon.
    // Taps still go to the icon because handoff requires movement into the keys.
    if (y >= height - touchSlop) return true
    return !overPanelModeButton(x, y) &&
        !(commandBar.visibility == VISIBLE && x >= commandBar.left && x < commandBar.right) &&
        !(aliasSuggestion.visibility == VISIBLE && x >= aliasSuggestion.left && x < aliasSuggestion.right) &&
        !(quickPasteButton.visibility == VISIBLE && x >= quickPasteButton.left && x < quickPasteButton.right) &&
        !(compactEditButton.visibility == VISIBLE && x >= compactEditButton.left && x < compactEditButton.right) &&
        !(restoreButton.visibility == VISIBLE && x >= restoreButton.left && x < restoreButton.right) &&
        !(x >= microphone.left && x < microphone.right && y >= microphone.top && y < microphone.bottom)
}

internal fun KeyboardHeader.overPanelModeButton(x: Float, y: Float) =
    collapseButton.visibility == VISIBLE && x >= collapseButton.left && x < collapseButton.right &&
        y >= collapseButton.top && y < collapseButton.bottom

internal fun KeyboardHeader.overInlineAutofill(x: Float, y: Float) = inlineAutofill.visibility == VISIBLE &&
    x >= inlineAutofill.left && x < inlineAutofill.right && y >= inlineAutofill.top && y < inlineAutofill.bottom

internal fun KeyboardHeader.renderPanel(p: Palette,words: List<String>,status: String,phase: VoicePhase,blocked: Boolean,recovery: Boolean,compact: Boolean,alternateSpelling: String?=null,recommendation: String?=null,swipeWhileFinishing: Boolean=false, gestureAlternatives: List<String> = emptyList(), typedLiteral: String? = null) {
    if (compactPanel.mode(compact)) { buttonStyle = null; requestLayout(); (parent as? View)?.requestApplyInsets() }
    val gradientEnd = keyboardTheme(context)?.gradientEnd(p.background)
    val prefs = Appearance.prefs(context)
    val toolbarTint = keyboardToolbarTint(p, prefs.getBoolean("borders", true))
    val overlay = windows.setColors(p, toolbarTint, gradientEnd)
    val panelColor = overlay.start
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
    val dockGradientEnd = overlay.end
    this.swipeWhileFinishing = !blocked && phase == VoicePhase.PROCESSING && swipeWhileFinishing
    voiceAvailable = !blocked && phase != VoicePhase.PROCESSING
    if (!canConfirm()) {
        volumeHold = null
        recordingReleasePending = false
        if (!startingHold) heldRecording = false
    }
    val recording = phase == VoicePhase.CONNECTING || phase == VoicePhase.LISTENING || phase == VoicePhase.PROCESSING
    if (recording && !active) commandBar.reset(notify = false)
    active = recording
    val iconColor = p.muted
    val compactInk = if (!compact || ColorUtils.calculateContrast(iconColor, dock.accent) >= 3) iconColor else dock.onAccent
    updatePanelStyling(compactInk)
    if (phase == VoicePhase.PROCESSING && compactMode) {
        compactProgress.indeterminateTintList = ColorStateList.valueOf(compactInk)
    }
    KeyboardIcons.tintHeaderButton(collapseButton, compactInk)
    KeyboardIcons.tintHeaderButton(cancelButton, compactInk)
    KeyboardIcons.tintHeaderButton(editorActionButton, compactInk)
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
    recordingBar.setLight(showWave,
        KeyboardRecordingLight.Style(p, surface, captionInk, compactInk, haze),
        listening = phase == VoicePhase.LISTENING)
    bird.render(phase, compactInk,
        automatic = !blocked && tools.displayedDictationStyling() == true)
    recordingBar.render(phase)
    bird.view.alpha = if (blocked) 0.38f else 1f
    suggestions.render(words, alternateSpelling, gestureAlternatives, recommendation,
        recovery || active || compact || editMode == KeyboardContextualEdit.SELECTED, p, u, typedLiteral)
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
    microphone.contentDescription = description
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
