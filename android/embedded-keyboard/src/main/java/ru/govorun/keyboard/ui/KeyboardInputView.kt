// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.*
import android.graphics.Rect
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
import kotlin.math.abs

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
            // The context menu is a zero-height sibling, like the clipboard pane. Never resize the IME.
            if (surfaceInitialized) surface.emojiMenu?.measure(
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
            if (surfaceInitialized) surface.emojiMenu?.layout(surface.left, surface.top, surface.right, surface.bottom)
            toolPane?.takeIf { it.visibility == View.VISIBLE }?.let {
                it.layout(header.left, header.top, header.right, surface.bottom)
            }
        }
        private var headerTouch = false
        private var headerSwipe = false
        private var headerDragged = false
        private var headerScrollStart = 0
        private var headerStartX = 0f
        private var headerStartY = 0f
        private val suggestionBounds = Rect()

        private fun sendToSurface(event: MotionEvent) {
            val local = MotionEvent.obtain(event)
            try {
                local.offsetLocation(-surface.left.toFloat(), -surface.top.toFloat())
                if (local.actionMasked == MotionEvent.ACTION_UP &&
                    (surface.isShortHeaderEntry(local.x, local.y) ||
                        (headerStartY < surface.top - header.touchSlop && surface.isStraightPullPastLetters(local.x, local.y)))
                ) local.action = MotionEvent.ACTION_CANCEL
                surface.routeKeyboardTouch(local)
            } finally {
                local.recycle()
            }
        }

        private fun cancelHeaderTouch(event: MotionEvent) {
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }

        private fun movedFromHeader(x: Float, y: Float) =
            KeyboardTouchPolicy.leftTapArea((x - headerStartX).toDouble(), (y - headerStartY).toDouble(), header.touchSlop.toFloat())

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (surfaceInitialized && surface.emojiMenu != null) return super.dispatchTouchEvent(event)
            val action = event.actionMasked
            if (header.suggestions.routeRemovalTouch(event) { cancelHeaderTouch(event) }) {
                headerTouch = false
                return true
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) header.foldingFromBird = false
            if (action == MotionEvent.ACTION_DOWN ||
                (action == MotionEvent.ACTION_POINTER_DOWN && !headerTouch && !headerSwipe && surface.typingPointer != -1)
            ) {
                val index = event.actionIndex
                val y = event.getY(index)
                if (y < surface.top && surface.extendsIntoHeader(event.getX(index) - surface.left, surface.top - y) &&
                    header.isShown && !header.active && !header.heldRecording && !header.floating &&
                    toolPane?.visibility != View.VISIBLE && !header.overInlineAutofill(event.getX(index) - header.left, y - header.top)
                ) {
                    headerTouch = false
                    headerSwipe = false
                    val redirected = event.withNewFingerAt(surface.top.toFloat())
                    return try { super.dispatchTouchEvent(redirected) } finally { redirected.recycle() }
                }
                if (action == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2 &&
                    y < surface.top && header.candidateScroll.isShown && !header.active &&
                    !header.heldRecording && !header.floating && toolPane?.visibility != View.VISIBLE) {
                    val x = event.getX(index)
                    header.candidateScroll.getDrawingRect(suggestionBounds)
                    offsetDescendantRectToMyCoords(header.candidateScroll, suggestionBounds)
                    if (suggestionBounds.contains(x.toInt(), y.toInt()) &&
                        header.suggestions.wordAt(x - suggestionBounds.left) &&
                        !header.overInlineAutofill(x - header.left, y - header.top)) {
                        surface.finishLetterBeforePick(event)
                    }
                }
            }
            if (action == MotionEvent.ACTION_DOWN) {
                headerSwipe = false
                headerDragged = false
                headerTouch = toolPane?.visibility != View.VISIBLE && surface.acceptsWordSwipes &&
                    header.acceptsSwipeOrigin(event.x - header.left, event.y - header.top)
                if (headerTouch) {
                    headerScrollStart = header.candidateScroll.scrollX
                    headerStartX = event.x
                    headerStartY = event.y
                }
            }
            val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            if (headerSwipe) {
                if (ended) headerSwipe = false
                sendToSurface(event)
                return true
            }
            if (!headerTouch) return super.dispatchTouchEvent(event)
            val scrolling = header.candidateScroll.scrollX != headerScrollStart &&
                abs(event.x - headerStartX) > 1.5f * abs(event.y - headerStartY)
            if (action == MotionEvent.ACTION_CANCEL || event.pointerCount != 1 ||
                header.active || header.heldRecording || toolPane?.visibility == View.VISIBLE ||
                scrolling
            ) {
                headerTouch = false
                return super.dispatchTouchEvent(event)
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (surface.beginHeaderSwipe(event, surface.left, surface.top)) {
                    cancelHeaderTouch(event)
                    headerTouch = false
                    headerSwipe = true
                    return true
                }
                headerDragged = headerDragged || movedFromHeader(event.x, event.y) ||
                    (0 until event.historySize).any { movedFromHeader(event.getHistoricalX(it), event.getHistoricalY(it)) }
            }
            if (action == MotionEvent.ACTION_UP) {
                headerTouch = false
                if (headerDragged || movedFromHeader(event.x, event.y)) {
                    // A drag that stayed in the strip is not a tap on a suggestion.
                    cancelHeaderTouch(event)
                    return true
                }
            }
            return super.dispatchTouchEvent(event) || headerTouch
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            if (headerInitialized) header.drawFloatingDockPreview(canvas)
            super.dispatchDraw(canvas)
            if (toolPane?.visibility == View.VISIBLE) return
            canvas.save()
            canvas.translate(surface.left.toFloat(), surface.top.toFloat())
            val fading = surface.drawTrail(canvas)
            val candidates = if (surface.releasedPreview != null && header.candidateScroll.isShown) {
                header.candidateScroll.getDrawingRect(suggestionBounds)
                offsetDescendantRectToMyCoords(header.candidateScroll, suggestionBounds)
                suggestionBounds.offset(-surface.left, -surface.top)
                suggestionBounds
            } else null
            surface.drawKeyPreview(canvas, -surface.top.toFloat(), candidates,
                if (headerInitialized) header.windows.colors else null)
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
    header = KeyboardHeader(this, pasteQuickClip = ::pasteQuickClip, dismissQuickClip = quickPaste::dismiss, recordingEditAvailable = ::recordingEditAvailable, tools = KeyboardToolActions(editState = ::toolEditState, clipboardAvailable = ::canUseClipboard, clipboard = ::openClipboard,
        pasteTimestamp = { quickPaste.pinnedTimestamp }, paste = ::pastePinnedClip,
        canOpenEmoji = { !surface.numeric && !surface.emoji }, openEmoji = { key("Эмодзи") },
        canSelectAll = ::canSelectAll, selectAll = ::selectAll, canCopySelection = ::canCopySelection, copySelection = ::copySelection,
        cutSelection = ::cutSelection,
        canAddDictationTerm = ::canAddSelectedDictationTerm, addDictationTerm = ::addSelectedDictationTerm, defaultEditAvailable = ::defaultEditAvailable, selfHostedEdits = ::selfHostedEdits, shortcuts = ::editShortcuts, selection = { editing.selection }, contextualRange = { currentInputConnection?.let(::editorSelection) }, shortEditMinimum = ::shortEditMinimum,
        previewStyle = ::previewStyle,
        editorRange = { currentInputConnection?.let(EditorOps::position) }, applyEdit = { style, selection -> improveText(style, expected = selection) }, toggleEdit = { improveText(undo = true) }, dictationStyling = { voice.dictationStylingEnabled }, displayedDictationStyling = { voice.displayedDictationStyling }, dictationStyleBlock = { voice.dictationStyleBlock }, toggleDictationStyling = { voice.toggleDictationStyling() }, dictationStyleName = { voice.dictationStyleName }), forget = ::forgetSuggestion, deleteDictation = ::deleteLastDictation, delete = { key("⌫") }, submit = ::compactEnter, startDeleteRepeat = ::startDeleteRepeat,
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
        englishSpaceBias = ::englishSpaceBias, suppressGlobe = ::suppressGlobeTap,
        typedLetterCount = { backspace.typedLetterCount },
        lastLetterTapTime = { backspace.lastLetterTap },
        startCursor = { beginCursor() }, selectByCursor = { moveCursor(it, extendSelection = true) },
        onSpaceDown = { typedSuggestions.prepareNextWordOnSpaceDown() })
        .apply { overlayHost = root; swipePreview = SwipePreview(this@createKeyboardInputView, this) }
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
