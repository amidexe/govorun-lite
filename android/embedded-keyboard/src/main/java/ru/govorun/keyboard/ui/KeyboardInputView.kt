// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.*
import android.os.*
import android.view.View
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.dictation.deleteLastDictation
import ru.govorun.keyboard.dictation.previewDictationDeletion
import ru.govorun.keyboard.dictation.restoreDictation
import ru.govorun.keyboard.editor.*
import ru.govorun.keyboard.*
import ru.govorun.keyboard.suggestions.forgetSuggestion

internal fun KeyboardService.createKeyboardInputView(): View {
    if (headerInitialized) clearInlineAutofill()
    visible = false
    closeToolPanel()
    toolPane = null
    if (headerInitialized) header.disposeTools()
    var navigationBottom = 0
    root = object : KeyboardSwipePanel(this,
        covered = { toolPane?.visibility == View.VISIBLE },
        systemBottom = { navigationBottom },
    ) {
        override fun onMeasure(width: Int, height: Int) {
            if (this.height == 0 && surfaceInitialized && !surface.compact && !header.floating && floatingKeys?.active != true) {
                val bottom = dockedKeyboardSystemBottom(this, window.window, rootWindowInsets) + keyboardExtraBottom(this)
                setPadding(paddingLeft, paddingTop, paddingRight, bottom)
            }
            val resolvedHeight = if (headerInitialized && header.floating &&
                View.MeasureSpec.getMode(height) != View.MeasureSpec.UNSPECIFIED) {
                View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(height), View.MeasureSpec.EXACTLY)
            } else height
            super.onMeasure(width, resolvedHeight)
            // The context menu is a zero-height sibling, like the clipboard pane. Never resize the IME.
            if (surfaceInitialized) surface.keyMenu?.measure(
                View.MeasureSpec.makeMeasureSpec(surface.measuredWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(surface.measuredHeight, View.MeasureSpec.EXACTLY),
            )
            toolPane?.takeIf { it.visibility == View.VISIBLE }?.measure(
                View.MeasureSpec.makeMeasureSpec(header.measuredWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(header.measuredHeight + surface.measuredHeight, View.MeasureSpec.EXACTLY),
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (headerInitialized) header.placeFloatingDock()
            if (surfaceInitialized) surface.keyMenu?.layout(surface.left, surface.top, surface.right, surface.bottom)
            toolPane?.takeIf { it.visibility == View.VISIBLE }?.let {
                it.layout(header.left, header.top, header.right, surface.bottom)
            }
        }
    }.apply {
        addOnLayoutChangeListener { v, l, _, r, _, previousLeft, _, previousRight, _ -> if (r - l != previousRight - previousLeft) v.requestApplyInsets() }
        setOnApplyWindowInsetsListener { v,insets ->
            navigationBottom = applyKeyboardWindowLayout(v,
                if (surfaceInitialized) surface else null,
                if (headerInitialized) header else null,
                surfaceInitialized && surface.compact, insets)
            insets
        }
    }
    header = KeyboardHeader(this, pasteQuickClip = ::pasteQuickClip, dismissQuickClip = quickPaste::dismiss, recordingEditAvailable = ::recordingEditAvailable, tools = KeyboardToolActions(acceptSwipe = wordEdit::acceptSwipe, editState = ::toolEditState, clipboardAvailable = ::canUseClipboard, clipboard = ::openClipboard,
        pasteTimestamp = { quickPaste.pinnedTimestamp }, paste = ::pastePinnedClip,
        moveCursor = { direction -> if (!voice.active) key(direction) },
        splitState = { if (surfaceInitialized) surface.splitState() else null },
        keysFloating = { floatingKeys?.active == true },
        toggleFloatingKeys = { floatingKeys?.toggle() },
        toggleSplit = {
            surface.splitState()?.let { split ->
                // The shared preference listener also handles changes from settings.
                Appearance.prefs(this).edit().putBoolean(splitPreference(resources), !split).apply()
            }
        },
        canOpenEmoji = { !surface.numeric && !surface.emoji }, openEmoji = { key("Эмодзи") },
        canSelectAll = ::canSelectAll, selectAll = ::selectAll, canCopySelection = ::canCopySelection, copySelection = ::copySelection,
        cutSelection = ::cutSelection,
        canAddDictationTerm = ::canAddSelectedDictationTerm, addDictationTerm = ::addSelectedDictationTerm, defaultEditAvailable = ::defaultEditAvailable, selfHostedEdits = ::selfHostedEdits, shortcuts = ::editShortcuts, selection = { editing.selection }, contextualRange = { currentInputConnection?.let(::editorSelection) }, shortEditMinimum = ::shortEditMinimum,
        previewStyle = ::previewStyle,
        editorRange = { currentInputConnection?.let(EditorOps::position) }, applyEdit = { style, selection -> improveText(style, expected = selection) }, toggleEdit = { improveText(undo = true) }, dictationStyling = { voice.dictationStylingEnabled }, displayedDictationStyling = { voice.displayedDictationStyling }, dictationStyleBlock = { voice.dictationStyleBlock }, toggleDictationStyling = { voice.toggleDictationStyling() }, dictationStyleName = { voice.dictationStyleName }), forget = ::forgetSuggestion, deleteDictation = ::deleteLastDictation,
        hasDictation = { dictationEditor.hasDeletionTarget(currentInputConnection) },
        previewDictation = ::previewDictationDeletion, delete = { key("⌫") }, submit = ::compactEnter, startDeleteRepeat = ::startDeleteRepeat,
        canSwipeDelete = { !password && Appearance.prefs(this).getBoolean(KeyboardPreferences.GESTURE_DELETE, true) },
        previewWords = ::previewDelete, finishWords = ::finishDelete,
        settings={ (application as EmbeddedVoiceProvider).openGovorun(this) },
        compact={ surface.compact = !surface.compact; keyboardLayout.onManualChange(currentInputEditorInfo, surface.compact); surface.emoji = false; resize() }, changeCompactDock=::changeCompactDock,
        microphoneAction={
        if (password || surface.numeric) { status = "Голос недоступен для этого поля"; refreshBar() }
        else if (voice.capturing || voice.phase == VoicePhase.CONNECTING) voice.stop()
        else if (voice.active) { status = "Обрабатываю…"; refreshBar() }
        else { RecoveryText.clear(); clearSlate(); voice.start(epoch) }
        },cancelVoice={ voice.cancel() },holdStart={ trigger ->
            if(!password && !surface.numeric && !voice.active) { RecoveryText.clear(); clearSlate();voice.start(epoch, trigger = trigger) }
        },holdStop={ improve -> voice.stop(improve) }, prepareVoice={
            if(visible && !password && !surface.numeric) voice.prepare(epoch)
        }, discardPreparedVoice=voice::discardPreparation, choose=::choose, restore={
            restoreDictation()
        })
    root.addView(header,LinearLayout.LayoutParams(-1,-2))
    surface = KeyboardSurface(this, ::key, ::recognize, { moveCursor(it) }, ::previewDelete, ::finishDelete, ::finishCursor, ::startDeleteRepeat, ::holdShift, canClearAll = { !voice.active }, preferredBoundaryKey = ::preferredKeyAtBoundary,
        preferAdjacent = ::preferAdjacentLetter, englishSpaceBias = ::englishSpaceBias, suppressGlobe = ::suppressGlobeTap,
        typedLetterCount = { backspace.typedLetterCount },
        lastLetterTapTime = { backspace.lastLetterTap },
        startCursor = { beginCursor() }, selectByCursor = { moveCursor(it, extendSelection = true) },
        onSpaceDown = { typedSuggestions.prepareNextWordOnSpaceDown() })
        .apply { swipePreview = SwipePreview(this@createKeyboardInputView, this) }
    surface.keyboardLayout = Appearance.prefs(this).savedKeyboardLayout()
    (root as KeyboardSwipePanel).attachKeys(header, surface)
    val host = FloatingKeyboardHost(this)
    // The first refresh when docking still sees the width of the moving window.
    // Re-evaluate the split command once Android has laid out the attached keys.
    surface.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
        val threshold = WIDE_KEYBOARD_DP * view.resources.displayMetrics.density
        if (view === surface && surface.supportsSplit &&
            (right - left >= threshold) != (oldRight - oldLeft >= threshold)) {
            scheduleHeaderRefresh()
        }
    }
    refreshBar()
    return host
}
