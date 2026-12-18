// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.*
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.Spring
import androidx.core.graphics.ColorUtils
import com.product.ui.BirdPress
import com.product.ui.ProductTokens
import kotlin.math.abs
import kotlin.math.roundToInt
import ru.govorun.keyboard.editor.CompactEditorAction
import ru.govorun.keyboard.editor.CompactEditorKeyGesture
import ru.govorun.keyboard.editor.KeyboardContextualEdit
import ru.govorun.keyboard.editor.KeyboardEditIcon
import ru.govorun.keyboard.editor.KeyboardLocalAction
import ru.govorun.keyboard.ui.*

/** One shared keyboard surface. Compact mode is a single voice dock, with no second key row. */
class KeyboardHeader(context: Context, internal val settings: () -> Unit, internal val compact: () -> Unit,
    internal val microphoneAction: () -> Unit, internal val cancelVoice: () -> Unit,
    internal val holdStart: (DictationTrigger) -> Unit, internal val holdStop: (Boolean) -> Unit,
    internal val prepareVoice: () -> Unit, internal val discardPreparedVoice: () -> Unit,
    private val choose: (String) -> Unit, internal val restore: () -> Unit,
    delete: () -> Unit, submit: () -> Unit, startDeleteRepeat: () -> HeldDeleteAction?,
    private val forget: (String) -> Unit = {},
    internal val deleteDictation: () -> Unit = {},
    internal val tools: KeyboardToolActions = KeyboardToolActions(),
    internal val changeCompactDock: (Boolean) -> Unit = {},
    private val recordingEditAvailable: () -> Boolean = { false },
    canSwipeDelete: () -> Boolean = { false },
    previewWords: (Int) -> Unit = {},
    finishWords: (Boolean) -> Unit = {},
    pasteQuickClip: (Long) -> Unit = {},
    dismissQuickClip: (Long) -> Unit = {},
) : FrameLayout(context) {
    internal var quickPasteOffer: Long? = null
        set(value) {
            if (field != value) requestLayout()
            field = value
        }
    internal var quickPasteEnabled = true
    internal val quickPasteButton = KeyboardQuickPasteButton(context, pasteQuickClip, dismissQuickClip)
    val candidatesContainer=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
    internal val inlineAutofill = KeyboardInlineAutofill(context, ::updateVoiceControls)
    internal val suggestions = KeyboardCandidateRow(context, candidatesContainer, choose, forget)
    val candidateScroll get() = suggestions.scroll
    internal val candidateStrip get() = suggestions.view
    internal val swipeHint = TextView(context).apply {
        textSize = KeyboardCandidateTypography.SIZE_SP
        typeface = KeyboardTypography.interfaceTypeface(context)
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        visibility = INVISIBLE
    }
    internal val windows = KeyboardWindows(this, ::selectPanelMode, ::scheduleFloatingCollapse)
    internal val commandBar = KeyboardCommandBar(context, tools, settings, ::togglePanelMode, ::showPanelModeMenu,
        { anchor, wholeField -> showEditStyles(anchor, inTools = true, wholeField = wholeField) }, ::updateVoiceControls)
    internal var editMode = KeyboardContextualEdit.NONE
        set(value) {
            if (field != value) requestLayout()
            field = value
        }
    internal var localAction: KeyboardLocalAction? = null
    internal var holdingRestore = false
    internal val aliasSuggestion = TextView(context).apply {
        textSize = KeyboardTypography.PANEL_LABEL_SP
        typeface = KeyboardTypography.interfaceTypeface(context)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        val density = resources.displayMetrics.density
        val iconSize = (18f * density).roundToInt()
        compoundDrawablePadding = (8f * density).roundToInt()
        val clipboard = context.getDrawable(KeyboardCommand.CLIPBOARD.icon)?.mutate()
        clipboard?.setBounds(0, 0, iconSize, iconSize)
        setCompoundDrawablesRelative(clipboard, null, null, null)
        setOnClickListener { localAction?.takeUnless { it.restore }?.run?.invoke() }
    }
    internal var voiceAvailable = true
    internal var recovering = false
    internal var swipeWhileFinishing = false
    val microphone: ImageButton = KeyboardIcons.headerButton(context, R.drawable.ic_govorun_bird, "Говорун: начать диктовку") {
        primaryAction()
    }
    val cancelButton: ImageButton = KeyboardIcons.headerButton(context, R.drawable.ic_dictation_cancel, "Отменить диктовку") { cancelRecording() }
    val dictationButton = KeyboardCaptionButton(context).apply {
        stateListAnimator = null; elevation = 0f
        textSize = 14f; isAllCaps = false; gravity = Gravity.CENTER; maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(0, 0, 0, 0)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    internal val compactProgress = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
        indeterminateDrawable = context.getDrawable(R.drawable.ic_keyboard_progress)
        isIndeterminate = true
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    internal val host = context.applicationContext as EmbeddedVoiceProvider
    internal val bird = host.createBird(context)
    internal val birdOnLeft get() = bird.onLeft
    internal val swipeFromLeft get() = !compactMode && birdOnLeft
    internal val ime = context as? InputMethodService
    internal val deleteButton = KeyboardIcons.headerButton(context, R.drawable.ic_backspace, "Удалить", delete)
    internal val deleteGesture = CompactEditorKeyGesture("⌫", startDeleteRepeat,
        { compactMode && !floating && canSwipeDelete() }, previewWords, finishWords)
    internal val enterGesture = CompactEditorKeyGesture("↵")
    val editorActionButton: ImageButton = KeyboardIcons.headerButton(context, R.drawable.ic_enter, "Новая строка", submit)
    internal var birdSlot = 40f
    internal var actionSlot = 36f
    internal var pastePreview: String? = null
    internal var compactEdge = 6f
    internal var buttonStyle: Pair<Palette, Boolean>? = null
    internal var captionInk = dictationButton.currentTextColor
    internal var editorAction: CompactEditorAction? = null
    internal val rowHeight: Int get() {
        val height = if (compactPanel.active && canHideImeStrip) DOCKED_COMPACT_HEIGHT_DP.toFloat() else ProductTokens.Size.Row.value
        return (height * resources.displayMetrics.density).roundToInt()
    }
    val collapseButton: ImageButton = KeyboardIcons.headerButton(
        context, R.drawable.ic_keyboard_commands, context.getString(R.string.keyboard_commands),
    ) {}.apply {
        setOnClickListener {
            if (compactMode) togglePanelMode() else commandBar.toggle()
        }
        setOnLongClickListener { anchor ->
            if (compactMode) showPanelModeMenu(anchor) else {
                settings()
                true
            }
        }
    }
    internal val compactPanel = KeyboardCompactPanel(this)
    internal val floatingDock by lazy { FloatingKeyboardDock(this) }
    internal var floating = false
        internal set
    internal var floatingVertical = false
    internal val dockedCompact get() = compactMode && !floatingDock.movable
    internal val showsCompactTextEdit get() = compactMode && commandBar.showsImprove()
    internal val insertingCompactLineBreak get() = compactMode && (active ||
        (ime?.currentInputEditorInfo?.inputType?.and(android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) ?: 0) != 0)
    internal val compactEdit = KeyboardEditIcon(context) {}
    internal val compactEditButton = compactEdit.view.apply {
        compactEdit.onHold {
            showEditStyles(it, wholeField = true)
            scheduleFloatingCollapse()
        }
        setOnClickListener {
            if (recordingBar.dropAnimating) return@setOnClickListener
            if (compactHistory() != KeyboardContextualEdit.NONE) tools.toggleEdit()
            else showEditStyles(this)
            scheduleFloatingCollapse()
        }
    }

    internal fun hasTextSelection() = !active && tools.editState() != KeyboardEditState.UNAVAILABLE &&
        tools.selection()?.let { it.first != it.second } == true
    internal fun panelHasSelection() = (!compactMode || showsCompactTextEdit) && hasTextSelection()
    internal fun compactHistory() = if (active || hasTextSelection()) KeyboardContextualEdit.NONE else when (tools.editState()) {
        KeyboardEditState.UNDO -> KeyboardContextualEdit.UNDO
        KeyboardEditState.REDO -> KeyboardContextualEdit.REDO
        else -> KeyboardContextualEdit.NONE
    }

    internal var dictationIconOn = false
    internal val restoreButton = KeyboardIcons.actionButton(context, R.drawable.ic_restore_dictation, "Вернуть текст") {
        if (compactMode) {
            if (canRestore()) runCompactRestore()
        } else if (localAction?.restore == true) localAction?.run?.invoke()
        else if (recovering && !active) restore()
    }.apply { visibility = GONE; background = null }
    internal val floatingSlotCount get() = if (floatingDock.collapsed) 1 else 5
    internal var u=resources.displayMetrics.density
    internal val timer=Handler(Looper.getMainLooper())
    internal val voiceCaption = KeyboardVoiceCaption(::updateVoiceControls)
    internal val collapseFloating = Runnable {
        if (floatingCanCollapse()) setFloatingCollapsed(true)
    }
    internal var keepFloatingOpen = false
    internal var floatingSelection = false
    internal var floatingRestore = false
    internal var phase=VoicePhase.READY
    internal var voiceStatus: String? = null
    internal var compactMode=false
    internal var active=false
    internal var expandDown: PointF? = null
    private var panelSwipeOwned = false
    internal val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    internal var volumeHold: Any? = null
    internal val press = BirdPress(resources.displayMetrics.density)
    internal val gestureDistance = 22f * resources.displayMetrics.density
    internal var downX = 0f
    internal var downY = 0f
    internal var downOnBird = false
    internal var foldingFromBird = false
    internal var furthestBirdDown = 0f
    internal var touchHold = false
    internal var heldRecording = false
    internal var recordingReleasePending = false
    internal var startingHold = false
    internal var voiceTouchOwner: View? = null
    internal var panelGesturesOnDown = true
    internal var voicePointerId = -1
    internal enum class CompactDrop { DISCARD }

    internal var compactDrop: CompactDrop? = null
    internal var birdOffsetOnDown = 0f
    internal var voiceVelocity: VelocityTracker? = null
    internal var previousBirdTouchX = 0f
    internal val birdReturnSpring = FloatSpringSpec(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = RecordingMotion.RETURN_STIFFNESS,
        visibilityThreshold = .5f,
    )
    internal var birdReturn: ValueAnimator? = null
    internal data class Notice(val message: String, val action: (() -> Unit)?)
    internal var notice: Notice? = null
    internal val clearNotice = Runnable {
        notice = null
        updateVoiceControls()
    }
    internal var pendingStylingFailure = false
    internal var birdFailure: ObjectAnimator? = null
    val recordingBar = KeyboardRecordingBar(context, animationEnded = ::updateVoiceControls)
    internal val hold = Runnable {
        if (microphone.isAttachedToWindow && microphone.isShown && canHold() && press.hold()) {
            touchHold = true
            beginHeldRecording(DictationTrigger.SCREEN_HOLD)
        }
    }

    internal val canSwipeLayout: Boolean get() = !(compactMode && KeyboardGeometry.landscape(resources)) &&
        !floating && !heldRecording && !recordingBar.dropAnimating

    fun canStartVolumeHold(): Boolean = volumeHoldAvailable()

    fun prepareVolumeHold(): Unit = prepareVolumeRecording()

    fun discardVolumePreparation(): Unit = discardPreparedVolumeRecording()

    fun startVolumeHold(): (() -> Unit)? = beginVolumeRecording()
    init {
        clipChildren = false; clipToPadding = false; outlineProvider = null
        isMotionEventSplittingEnabled = true
        listOf(recordingBar, collapseButton, deleteButton, editorActionButton, dictationButton, candidateStrip, swipeHint, commandBar,
            inlineAutofill, aliasSuggestion, quickPasteButton, bird.view, microphone,
            compactEdit.view, compactProgress, cancelButton).forEach { addView(it) }
        candidateScroll.id = R.id.keyboard_suggestions
        listOf(collapseButton, compactEditButton, deleteButton, cancelButton, editorActionButton).forEach {
            it.background = null
        }
        compactPanel.attach()
        addView(restoreButton)
        deleteButton.isSoundEffectsEnabled = false
        editorActionButton.isSoundEffectsEnabled = false
        deleteButton.setOnTouchListener(deleteGesture)
        editorActionButton.setOnTouchListener(enterGesture)
        microphone.setImageDrawable(null)
        microphone.background = null
        microphone.accessibilityDelegate = voiceAccessibilityDelegate()
        val voiceTouch = OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (voiceTouchOwner != null) {
                        if (voiceTouchOwner !== view) return@OnTouchListener false
                        finishVoiceTouch()
                    }
                    stopBirdReturn()
                    birdFailure?.let {
                        if (it.isRunning) {
                            it.cancel()
                            moveBird(0f)
                        }
                        birdFailure = null
                    }
                    birdOffsetOnDown = bird.view.translationX
                    panelGesturesOnDown = Appearance.prefs(context).keyboardPanelGesturesEnabled()
                    voiceTouchOwner = view
                    voicePointerId = event.getPointerId(0)
                    voiceVelocity = VelocityTracker.obtain().apply { addMovement(event) }
                    downX = event.rawX
                    downY = event.rawY
                    previousBirdTouchX = downX
                    val x = event.x + microphone.left
                    val y = event.y + microphone.top
                    val onBird = x in bird.view.left.toFloat()..<bird.view.right.toFloat() &&
                        y in bird.view.top.toFloat()..<bird.view.bottom.toFloat()
                    downOnBird = onBird && !floating && canSwipeDictation() && !recordingBar.cancelAnimating
                    foldingFromBird = onBird && y < height - touchSlop && panelGesturesOnDown && canFoldFromBird()
                    furthestBirdDown = 0f
                    setBirdPressed(true)
                    press.down(downX, downY)
                    touchHold = canConfirm()
                    if (canHold()) {
                        prepareVoice()
                        timer.postDelayed(hold, BirdPress.HOLD_DELAY_MS)
                    }
                }
                MotionEvent.ACTION_MOVE -> if (voiceTouchOwner === view) {
                    val pointer = event.findPointerIndex(voicePointerId)
                    if (pointer >= 0) {
                        voiceVelocity?.addMovement(event)
                        trackBirdTouch(event.getRawX(pointer), event.getRawY(pointer))
                    } else {
                        finishVoiceTouch()
                        updateVoiceControls()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val pointer = event.actionIndex
                    if (voiceTouchOwner === view && event.getPointerId(pointer) == voicePointerId) {
                        finishVoiceTouch(event.takeUnless { (it.flags and MotionEvent.FLAG_CANCELED) != 0 })
                        updateVoiceControls()
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> foldingFromBird = false
                MotionEvent.ACTION_CANCEL -> if (voiceTouchOwner === view) {
                    finishVoiceTouch()
                    updateVoiceControls()
                }
            }
            true
        }
        microphone.setOnTouchListener(voiceTouch)
    }

    internal fun showEditMinimum(minimum: Int) {
        windows.dismissEdit()
        showNotice(resources.getQuantityString(com.product.ui.R.plurals.text_edit_minimum, minimum, minimum))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!floating) return dispatchPanelTouch(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) timer.removeCallbacks(collapseFloating)
        val handled = floatingDock.dispatchTouch(event, !press.holding && !active && !recordingBar.cancelAnimating,
            undock = { changeCompactDock(true); setFloatingCollapsed(false) },
            returnBottom = { changeCompactDock(false) }) {
            super.dispatchTouchEvent(it)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> scheduleFloatingCollapse()
        }
        return handled
    }

    private fun dispatchPanelTouch(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            panelSwipeOwned = false
            val inStrip = event.x >= 0 && event.x < width && event.y >= 0 && event.y < height
            expandDown = if (compactMode && inStrip && !overInlineAutofill(event.x, event.y) && canSwipeLayout &&
                Appearance.prefs(context).keyboardPanelGesturesEnabled()) PointF(event.x, event.y) else null
        } else if (!panelSwipeOwned && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            val threshold = if (action == MotionEvent.ACTION_MOVE) touchSlop.toFloat() else gestureDistance
            if (isExpandSwipe(event, threshold)) {
                // End the child's touch stream before committing the panel gesture on release.
                panelSwipeOwned = true
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
            }
        }
        val owned = panelSwipeOwned
        val toggle = action == MotionEvent.ACTION_UP && owned && expandDown != null && canSwipeLayout &&
            isExpandSwipe(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) panelSwipeOwned = false
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
            action == MotionEvent.ACTION_POINTER_DOWN) expandDown = null
        if (toggle) compact()
        return owned || super.dispatchTouchEvent(event) || expandDown != null
    }

    internal fun moveBird(offset: Float) {
        bird.view.translationX = offset
        recordingBar.setBirdOffset(offset)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleFloatingCollapse()
    }

    override fun onDetachedFromWindow() {
        windows.reset()
        commandBar.reset()
        voiceCaption.detach()
        timer.removeCallbacksAndMessages(null)
        deleteGesture.cancel(deleteButton)
        enterGesture.cancel(editorActionButton)
        if (floating) {
            floatingDock.setCollapsed(true)
            floatingDock.detach()
        }
        expandDown = null
        volumeHold = null
        if (voiceTouchOwner != null) finishVoiceTouch() else discardPreparedVoice()
        stopBirdReturn()
        moveBird(0f)
        super.onDetachedFromWindow()
    }

    fun signalDictationStylingFailure(): Unit = showDictationStyleFailure()

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        u = resources.displayMetrics.density
        if (floating) {
            floatingVertical = floatingDock.isVertical(width, MeasureSpec.getSize(h))
            val length = floatingDock.length
            val thickness = (DOCKED_COMPACT_HEIGHT_DP * u).roundToInt()
            val dockWidth = if (floatingVertical) thickness else floatingDock.horizontalWidth(width)
            val dockHeight = if (floatingVertical) length else thickness
            val slot = (if (floatingVertical) dockHeight else dockWidth) / floatingSlotCount
            setMeasuredDimension(dockWidth, dockHeight)
            for (view in listOf(deleteButton, cancelButton, restoreButton, collapseButton, compactEdit.view, bird.view,
                microphone, editorActionButton, recordingBar)) {
                val w = if (view === recordingBar) dockWidth else if (floatingVertical) thickness else slot
                val h = if (view === recordingBar) dockHeight else if (floatingVertical) slot else thickness
                val side = minOf(w, h)
                view.measure(MeasureSpec.makeMeasureSpec(if (view === bird.view) side else w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(if (view === bird.view) side else h, MeasureSpec.EXACTLY))
            }
            if (dockedCompact) compactPanel.measure(dockWidth, dockHeight)
            return
        }
        val widthUnits = width / u
        // Snap each full toolbar slot once so adjacent touch targets share a single pixel boundary.
        birdSlot = if (compactMode) 48f else (COMMAND_ACTION_DP * u).roundToInt() / u
        compactEdge = if (compactMode) 6f else (COMMAND_EDGE_DP * u).roundToInt() / u
        val strip = rowHeight / u
        setMeasuredDimension(width, rowHeight + if (compactMode) compactRowTop() else 0)
        fun size(view: View, widthUnits: Float, heightUnits: Float = strip) {
            view.measure(MeasureSpec.makeMeasureSpec((widthUnits * u).roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((heightUnits * u).roundToInt(), MeasureSpec.EXACTLY))
        }
        val controlWidth = if (compactMode) minOf(birdSlot, widthUnits / floatingSlotCount) else birdSlot
        val contentPx = if (compactMode) width - 2 * ((compactEdge + birdSlot) * u).roundToInt()
            else commandContentWidth(width, u)
        val content = contentPx / u
        if (!compactMode && commandBar.visibility == VISIBLE) commandBar.fit(contentPx)
        actionSlot = if (compactMode) controlWidth else 36f
        size(collapseButton, controlWidth)
        size(deleteButton, controlWidth)
        size(cancelButton, controlWidth)
        size(editorActionButton, controlWidth)
        size(recordingBar, widthUnits, measuredHeight / u)
        size(bird.view, controlWidth, controlWidth)
        size(microphone, if (compactMode) controlWidth else widthUnits - birdX(widthUnits))
        size(dictationButton, content)
        measureToolbarActions(contentPx.coerceAtLeast(0), (controlWidth * u).roundToInt())
        size(candidateStrip, content)
        size(swipeHint, content)
        size(commandBar, content)
        val suggestionInset = (8 * u).roundToInt()
        aliasSuggestion.setPadding(suggestionInset, 0, suggestionInset, 0)
        aliasSuggestion.measure(MeasureSpec.makeMeasureSpec(contentPx.coerceAtLeast(0), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY))
        size(inlineAutofill, content)
        compactPanel.measure(width, rowHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = layoutHeaderChildren(changed, l, t, r, b)

    fun render(p: Palette,words: List<String>,status: String,phase: VoicePhase,blocked: Boolean,recovery: Boolean,compact: Boolean,alternateSpelling: String?=null,recommendation: String?=null,swipeWhileFinishing: Boolean=false, gestureAlternatives: List<String> = emptyList(), typedLiteral: String? = null): Unit = renderPanel(p, words, status, phase, blocked, recovery, compact, alternateSpelling, recommendation, swipeWhileFinishing, gestureAlternatives, typedLiteral)

    internal var floatingPalette: Pair<Palette, Int?>? = null
}
