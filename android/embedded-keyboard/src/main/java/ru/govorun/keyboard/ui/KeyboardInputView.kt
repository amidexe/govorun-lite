// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.suggestions.addDictionaryWord
import android.content.*
import android.os.*
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.dictation.deleteLastDictation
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
    root = object : LinearLayout(this) {
        override fun onMeasure(width: Int, height: Int) {
            if (this.height == 0 && surfaceInitialized && !surface.compact && !header.floating) {
                val bottom = dockedKeyboardSystemBottom(this, window.window, rootWindowInsets) + keyboardExtraBottom(this)
                setPadding(paddingLeft, paddingTop, paddingRight, bottom)
            }
            val resolvedHeight = if (headerInitialized && header.floating &&
                View.MeasureSpec.getMode(height) != View.MeasureSpec.UNSPECIFIED) {
                View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(height), View.MeasureSpec.EXACTLY)
            } else height
            super.onMeasure(width, resolvedHeight)
            toolPane?.takeIf { it.visibility == View.VISIBLE }?.measure(
                View.MeasureSpec.makeMeasureSpec(header.measuredWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(header.measuredHeight + surface.measuredHeight, View.MeasureSpec.EXACTLY),
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (headerInitialized) header.placeFloatingDock()
            toolPane?.takeIf { it.visibility == View.VISIBLE }?.let {
                it.layout(header.left, header.top, header.right, surface.bottom)
            }
        }
        private var headerTouch = false
        private var headerSwipe = false

        private fun sendToSurface(event: MotionEvent) {
            val local = MotionEvent.obtain(event)
            try {
                local.offsetLocation(-surface.left.toFloat(), -surface.top.toFloat())
                surface.dispatchTouchEvent(local)
            } finally {
                local.recycle()
            }
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (toolPane?.visibility == View.VISIBLE) return super.dispatchTouchEvent(event)
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                headerSwipe = false
                headerTouch = surface.acceptsWordSwipes &&
                    header.allowsSwipeStart(event.x - header.left, event.y - header.top)
            }
            val startedInHeader = headerTouch
            val collapsingStrip = startedInHeader && !headerSwipe &&
                action == MotionEvent.ACTION_MOVE && header.ownsDownwardSwipe(event)
            if (startedInHeader && !headerSwipe && action == MotionEvent.ACTION_MOVE && event.pointerCount == 1 &&
                event.y >= surface.top && surface.acceptsWordSwipes && !header.awaitingDownwardSwipe
            ) {
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
                headerSwipe = true
            }
            val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || collapsingStrip
            val handledBySwipe = headerSwipe
            if (startedInHeader) {
                if (ended || event.pointerCount > 1) {
                    headerTouch = false
                    headerSwipe = false
                }
                if (!handledBySwipe && ended && action != MotionEvent.ACTION_CANCEL) {
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        sendToSurface(cancel)
                    } finally {
                        cancel.recycle()
                    }
                } else {
                    sendToSurface(event)
                }
            }
            return handledBySwipe || super.dispatchTouchEvent(event) || startedInHeader
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            if (headerInitialized) header.drawFloatingDockPreview(canvas)
            super.dispatchDraw(canvas)
            if (toolPane?.visibility == View.VISIBLE) return
            canvas.save()
            canvas.translate(surface.left.toFloat(), surface.top.toFloat())
            val fading = surface.drawTrail(canvas)
            surface.drawKeyPreview(canvas, -surface.top.toFloat())
            canvas.restore()
            if (fading) postInvalidateOnAnimation()
        }
    }.apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; addOnLayoutChangeListener { v, l, _, r, _, previousLeft, _, previousRight, _ -> if (r - l != previousRight - previousLeft) v.requestApplyInsets() }
        setOnApplyWindowInsetsListener { v,insets ->
            navigationBottom = applyKeyboardWindowLayout(v,
                if (surfaceInitialized) surface else null,
                if (headerInitialized) header else null,
                surfaceInitialized && surface.compact, insets)
            insets
        }
    }
    header = KeyboardHeader(this, pasteQuickClip = ::pasteQuickClip, dismissQuickClip = quickPaste::dismiss, dismissAutofill = ::dismissInlineAutofill, recordingEditAvailable = ::recordingEditAvailable, tools = KeyboardToolActions(editState = ::toolEditState, clipboardAvailable = ::canUseClipboard, clipboard = ::openClipboard,
        canSelectAll = ::canSelectAll, selectAll = ::selectAll, canCopySelection = ::canCopySelection, copySelection = ::copySelection,
        canAddDictationTerm = ::canAddSelectedDictationTerm, addDictationTerm = ::addSelectedDictationTerm, defaultEditAvailable = ::defaultEditAvailable, selfHostedEdits = ::selfHostedEdits, shortcuts = ::editShortcuts, selection = { editing.selection }, contextualRange = { currentInputConnection?.let(::editorSelection) }, shortEditMinimum = ::shortEditMinimum, editorRange = { currentInputConnection?.let(EditorOps::position) }, applyEdit = { style, selection -> improveText(style, expected = selection) }, toggleEdit = { improveText(undo = true) }, dictationStyling = { voice.dictationStylingEnabled }, displayedDictationStyling = { voice.displayedDictationStyling }, dictationStyleBlock = { voice.dictationStyleBlock }, toggleDictationStyling = { voice.toggleDictationStyling() }, dictationStyleName = { voice.dictationStyleName }), forget = ::forgetSuggestion, deleteDictation = ::deleteLastDictation, delete = { key("⌫") }, submit = ::compactEnter, startDeleteRepeat = ::startDeleteRepeat,
        canSwipeDelete = { !password && Appearance.prefs(this).getBoolean(KeyboardPreferences.GESTURE_DELETE, true) },
        previewWords = ::previewDelete, finishWords = ::finishDelete, addDictionaryWord = ::addDictionaryWord,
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
    surface = KeyboardSurface(this, ::key, ::recognize, ::moveCursor, ::previewDelete, ::finishDelete, ::finishCursor, ::startDeleteRepeat, ::holdShift, canClearAll = { !voice.active }, preferredBoundaryKey = ::preferredKeyAtBoundary,
        englishSpaceBias = ::englishSpaceBias, suppressGlobe = ::suppressGlobeTap,
        lastLetterTapTime = { backspace.lastLetterTap })
        .apply { overlayHost = root }
    surface.russian=Appearance.prefs(this).getString("language","ru")!="en"
    root.addView(surface)
    // The view below the keycaps belongs to the IME until the system navigation inset.
    var lowerTouch = false
    root.setOnTouchListener { view, event ->
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            lowerTouch = surface.acceptsWordSwipes && event.y >= surface.bottom && event.y < view.height - navigationBottom
        }
        if (!lowerTouch) return@setOnTouchListener false
        val forwarded = android.view.MotionEvent.obtain(event)
        try {
            forwarded.offsetLocation(-surface.left.toFloat(), -surface.top.toFloat())
            surface.dispatchTouchEvent(forwarded)
        } finally {
            forwarded.recycle()
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                lowerTouch = false
            }
        }
    }
    refreshBar(); return root
}
