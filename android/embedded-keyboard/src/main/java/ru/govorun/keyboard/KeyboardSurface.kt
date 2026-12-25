// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.animation.ValueAnimator
import android.content.Context
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import android.graphics.*
import android.os.*
import android.view.*
import android.view.accessibility.*
import kotlin.math.*
import ru.govorun.keyboard.editor.SpaceCursorGesture
import ru.govorun.keyboard.editor.WordDeleteDrag
import ru.govorun.keyboard.editor.compactEditorAction
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.ui.*
import ru.govorun.swipecore.GestureInput

enum class KeyboardPage { LETTERS, SYMBOLS, MORE_SYMBOLS, NUMBER_PAD }

internal enum class NumericKeyboard { NUMBER, PHONE_OR_DATETIME }

internal data class KeyboardThemePreviewStyle(val palette: Palette, val contours: Boolean, val keyDepth: Boolean)

/** The very same key rectangles drive drawing, hit testing and model coordinates. */
class KeyboardSurface(context: Context, val action: (String) -> Unit,
    val swipe: (List<TracePoint>) -> Unit,
    val cursor: (Int) -> Unit, val previewDelete: (Int) -> Unit = {},
    val finishDelete: (Boolean) -> Unit = {},
    val finishCursor: (Boolean) -> Unit = {},
    startDeleteRepeat: () -> HeldDeleteAction?,
    private val onShiftHold: () -> Boolean = { false },
    private val canClearAll: () -> Boolean = { true },
    internal val preferredBoundaryKey: (Char) -> Char? = { null },
    internal val englishSpaceBias: (Char) -> Float = { 0f },
    internal val suppressGlobe: (Long) -> Boolean = { false },
    internal val typedLetterCount: () -> Int = { 0 },
    internal val lastLetterTapTime: () -> Long? = { null },
    internal val startCursor: () -> Boolean = { true },
    private val selectByCursor: (Int) -> Unit = cursor,
    internal val onSpaceDown: () -> Unit = {},
    internal val preferAdjacent: (Char, Char, Float) -> Boolean = { _, _, _ -> false },
) : View(context) {
    internal var themePreview: KeyboardThemePreviewStyle? = null
        private set

    internal fun setThemePreview(palette: Palette, contours: Boolean, keyDepth: Boolean) {
        val style = KeyboardThemePreviewStyle(palette, contours, keyDepth)
        if (themePreview == style) return
        themePreview = style
        invalidate()
    }

    internal var keyboardLayout = KeyboardLayout.RUSSIAN
    val russian get() = keyboardLayout.russian
    internal val swipeAlphabet get() = if (russian) GestureInput.ALPHABET else GestureInput.ENGLISH_ALPHABET
    var upper = false
    internal var capsLocked = false

    internal fun updateCase(upper: Boolean, capsLocked: Boolean) {
        if (this.upper == upper && this.capsLocked == capsLocked) return
        this.upper = upper
        this.capsLocked = capsLocked
        keyAccessibility.invalidateRoot()
        invalidate()
    }
    internal var symbolRow: SymbolRow? = null
    internal val visibleSymbolRow get() = symbolRow?.takeIf {
        !numeric && !compact && !privateField && it.visibleIn(KeyboardGeometry.landscape(resources))
    }
    internal var hasTypedSymbol = false
    internal val isSymbolPage get() = page == KeyboardPage.SYMBOLS || page == KeyboardPage.MORE_SYMBOLS
    var page = KeyboardPage.LETTERS
        set(value) {
            field = value
            if (!isSymbolPage) hasTypedSymbol = false
        }
    internal var numericKeyboard: NumericKeyboard? = null
    internal val numeric get() = numericKeyboard != null
    var compact = false
    var privateField = false
    internal var rawKeyEditor = false
    var emoji = false
        set(value) {
            if (value && !field) emojiPanel.open()
            if (!value && field) {
                dismissKeyMenu()
                cancelEmojiSearchMotion()
                emojiScroll.cancel()
            }
            field = value
        }
    var punctuation = ","
    internal var enterAction = compactEditorAction(null)
    val enterIcon get() = enterAction.icon
    internal val emojiPanel by lazy { KeyboardEmojiPanel(context, ::postInvalidateOnAnimation) }
    internal val emojiScroll by lazy { EmojiGridScroll(this) }
    var emojiHistoryAllowed = true
    internal var emojiToolbarHeight = 0
    internal val emojiSearching get() = emoji && emojiPanel.searching
    internal var emojiSearchOffset = 0f
        private set
    private var searchMotion: ValueAnimator? = null
    private var previousSurfaceHeight = 0
    private var previousSearchLayout = false
    private var emojiSearchTravel = 0f
    internal val searchResultsHeight get() = if (emojiSearching) (emojiPanel.searchRowHeight * d).roundToInt() else 0
    internal val visiblePage get() = if (emojiSearching) emojiPanel.searchPage else page
    internal val visibleRussian get() = if (emojiSearching) emojiPanel.searchRussian else russian
    internal val visibleUpper get() = if (emojiSearching) emojiPanel.searchUpper else upper
    val keys = ArrayList<KeyArea>()
    internal val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal var keyTypeface = KeyboardTypography.typeface(context)
    internal val fontSize = KeyboardFontSize(context)
    internal val icons = KeyboardIcons(context)
    internal val handler = Handler(Looper.getMainLooper())
    internal val symbolPopup = KeyboardSymbolPopup(this) { value ->
        val literal = down?.value?.startsWith(LITERAL_KEY) == true
        try { activate(if (literal) LITERAL_KEY + value else value) } finally { cancelTouch() }
    }
    internal var swipePreview: ru.govorun.keyboard.editor.SwipePreview? = null
    internal val trace = ArrayList<TracePoint>()
    internal var traceOverflow = false
    internal var onSwipeOverflow: ((Int, Long, Int) -> Unit)? = null
    // A letter tap may resolve to a neighbour. Movement, holds and swipes keep the physical origin.
    internal var literalDrag = false
    internal var adjacentTap: KeyArea? = null
    internal var down: KeyArea? = null
    internal var releasedPreview: ReleasedLetterPreview? = null
    internal var downX = 0f; internal var downY = 0f
    internal var swiping = false; internal var movedSpace = false; internal var held = false
    internal var letterTop = 0f; internal var letterBottom = 0f
    internal var centeredBottomGap = 0
    internal var d = resources.displayMetrics.density
    internal val visualTrail=SwipeTrail()
    internal val previewBackground = ru.govorun.keyboard.ui.KeyboardOverlayBackground()
    internal var overlayHost: View? = null
    internal val expireTrail = Runnable {
        visualTrail.clear()
        (overlayHost ?: this).invalidate()
    }
    internal var spaceAbandoned=false
    internal var spaceSwipeAction: String? = null
    internal var spaceCursorStarted = false
    internal val cursorFeedback get() = cursorEnabledForTouch && spaceCursor.holding
    internal val spaceCursorHold = Runnable {
        if (!swiping && down?.value == "Пробел" && activateSpaceCursor()) invalidate()
    }
    internal fun activateSpaceCursor(): Boolean {
        if (!spaceCursor.hold()) return false
        if (!spaceCursorStarted) {
            if (!startCursor()) return false
            spaceCursorStarted = true
            spaceCursor.markReady(SystemClock.uptimeMillis())
            performKeyboardHaptic(HapticFeedbackConstants.KEYBOARD_RELEASE)
        }
        return true
    }
    internal var pendingDelete = false
    internal val deleteDrag = WordDeleteDrag()
    internal var edgeStart = false
    internal val wordSwipeLayout: Boolean
        get() = page == KeyboardPage.LETTERS && !emoji && !numeric && !compact
    internal var supportsSplit = false
    internal var floatingKeys = false
    internal var splitWing = 0f
    internal var practiceWordSwipes = false
    internal val acceptsWordSwipes: Boolean
        get() = wordSwipeLayout && !privateField && !rawKeyEditor && (practiceWordSwipes || Appearance.prefs(context).getBoolean(KeyboardPreferences.WORD_SWIPE, true))
    private var rowScale = 1f
    private var rowGeometryChanged = false
    internal var keyLabelScale = 1f
        private set
    private var windowHeightPx = 0
    internal var windowContentTop = 0
        private set
    internal var baseGrid = KeyboardGeometry.grid(resources, false, width, windowHeightPx)
        private set
    internal val firstRowInset get() = baseGrid.firstFace - baseGrid.faceInset * rowScale
    private fun faceInset(height: Float) = minOf(baseGrid.faceInset * rowScale, height / 4f)
    internal fun keyFaceInset(key: KeyArea) = faceInset(key.rect.height())
    internal val bottomFaceHeight get() = (bottomRowHeight - 2 * faceInset(bottomRowHeight)).roundToInt()
    internal val rowHeight get() = baseGrid.letterPitch * rowScale
    internal val extraHeight get() = baseGrid.extraPitch * rowScale
    internal val bottomRowHeight get() = baseGrid.bottomPitch * rowScale
    internal val numberRow get() = with(Appearance.prefs(context)) {
        extraRow() == ExtraRow.DIGITS && (!KeyboardGeometry.landscape(resources) ||
            getBoolean(KeyboardPreferences.LANDSCAPE_DIGITS, true))
    }
    internal val repeatDelete = BackspaceRepeat(handler, startDeleteRepeat, canClearAll) { held = true }
    internal var utilityKey = KeyboardUtilityKey.LANGUAGE
        private set
    internal val emojiKey get() = utilityKey == KeyboardUtilityKey.EMOJI
    internal val alternate = Runnable {
        if (emojiSearching && down?.let { !emojiPanel.canPin(it.value) } == true) return@Runnable
        if (down?.value == "⇧") {
            held = onShiftHold()
            return@Runnable
        }
        if (down?.let(::holdEmoji) == true) return@Runnable
        if (!swiping && !movedSpace && holdsEmoji(down?.value)) {
            held = true
            action("Эмодзи")
            return@Runnable
        }
        if (!swiping && !movedSpace && down?.let(::showSymbolAlternates) == true) return@Runnable
    }
    init { isFocusable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateWindowHeight()
    }
    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        updateWindowHeight()
    }

    private fun updateWindowHeight() {
        val metrics = context.getSystemService(WindowManager::class.java).currentWindowMetrics
        val height = metrics.bounds.height()
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        windowContentTop = metrics.bounds.top + bars.top
        windowHeightPx = if (KeyboardGeometry.landscape(resources)) height
            else (height - bars.top - bars.bottom).coerceAtLeast(1)
        requestLayout()
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        d = KeyboardGeometry.unit(width, resources)
        if (compact) {
            setMeasuredDimension(width, 0)
            return
        }
        val prefs = Appearance.prefs(context)
        // One optional row on every text page, regardless of its contents.
        val extra = numberRow || visibleSymbolRow != null
        val grid = if (floatingKeys) KeyboardGeometry.floatingGrid(resources.displayMetrics.density, extra)
            else KeyboardGeometry.grid(resources, extra, width, windowHeightPx)
        val percent = KeyboardPreferences.height(prefs, KeyboardGeometry.landscape(resources))
        val requestedScale = KeyboardHeight.scale(percent)
        val toolbar = if (emoji) emojiToolbarHeight + searchResultsHeight else 0
        val target = (grid.exteriorHeight + grid.resizableHeight * requestedScale).roundToInt() + toolbar
        val height = resolveSize(target, h)
        val scale = if (height == target || grid.resizableHeight == 0f) requestedScale
            else (height - toolbar - grid.exteriorHeight).coerceAtLeast(0f) / grid.resizableHeight
        if (grid != baseGrid || scale != rowScale) rowGeometryChanged = true
        baseGrid = grid
        rowScale = scale
        keyLabelScale = scale.coerceAtMost(1f)
        setMeasuredDimension(width, height)
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (changed || rowGeometryChanged) {
            rowGeometryChanged = false
            rebuild()
        }
        if (emojiSearching && !previousSearchLayout) {
            emojiSearchTravel = (height - previousSurfaceHeight).coerceIn(0, searchResultsHeight).toFloat()
            animateEmojiSearch(emojiSearchTravel, 0f)
        }
        previousSearchLayout = emojiSearching
        previousSurfaceHeight = height
    }

    internal fun closeEmojiSearch() {
        animateEmojiSearch(emojiSearchOffset, emojiSearchTravel) {
            if (!emojiSearching) return@animateEmojiSearch
            emojiPanel.select(KeyboardEmojiPanel.CLOSE, russian)
            emojiSearchOffset = 0f
            requestLayout()
            rebuild()
        }
    }

    private fun animateEmojiSearch(from: Float, to: Float, finished: () -> Unit = {}) {
        cancelEmojiSearchMotion()
        if (from == to) { finished(); return }
        emojiSearchOffset = from
        val motion = ValueAnimator.ofFloat(from, to)
        searchMotion = motion
        motion.duration = 145L
        motion.interpolator = DecelerateInterpolator()
        motion.addUpdateListener { emojiSearchOffset = it.animatedValue as Float; postInvalidateOnAnimation() }
        motion.doOnEnd {
            if (searchMotion === motion) {
                searchMotion = null
                finished()
            }
        }
        motion.start()
    }

    private fun cancelEmojiSearchMotion() {
        val motion = searchMotion
        searchMotion = null
        motion?.cancel()
        emojiSearchOffset = 0f
    }

    fun rebuild() {
        cancelTouch()
        if (emoji) emojiPanel.refresh(emojiHistoryAllowed)
        rebuildKeys()
    }

    fun centers(): Map<Char, Pair<Float, Float>> = letterCenters()
    fun letterBounds(): Map<Char,FloatArray> = normalizedLetterBounds(trace)
    internal val letterLayer = LetterKeyLayer()
    override fun onDraw(canvas: Canvas) = drawKeyboardKeys(canvas)

    internal class EmojiDrag(val key: KeyArea, val section: String?, face: RectF, startX: Float, startY: Float) {
        // The clipped hit rectangle can be shorter than the painted cell at a scroll edge.
        private val offsetX = face.centerX() - startX
        private val offsetY = face.centerY() - startY
        var x = startX
        var y = startY
        val centerX get() = x + offsetX
        val centerY get() = y + offsetY
        var moved = false
        var edge = 0
        var lastFrame = 0L
        var target: String? = null
        private var minScroll = 0f
        private var maxScroll = 0f

        fun limitScroll(items: List<String>, columns: Int, row: Float, grid: RectF, offset: Float) {
            val first = offset + centerY - grid.top - (items.indexOf(key.value) / columns + .5f) * row
            val last = first + ((items.size + columns - 1) / columns) * row
            minScroll = minOf(first, offset)
            maxScroll = maxOf(last - grid.height(), offset)
        }

        fun edgeAt(grid: RectF, edgeSize: Float) = when {
            y <= grid.top + edgeSize -> -1
            y >= grid.bottom - edgeSize -> 1
            else -> 0
        }

        fun scrollStep(offset: Float, density: Float, now: Long): Float {
            val elapsed = if (lastFrame == 0L) 16L else (now - lastFrame).coerceIn(1L, 32L)
            lastFrame = now
            // Preserve the old speed of 200 dp/s, without 32 dp jumps into the next category.
            return (offset + edge * density * .2f * elapsed).coerceIn(minScroll, maxScroll) - offset
        }
    }
    internal var keyMenu: View? = null
    internal var emojiDrag: EmojiDrag? = null
    internal var emojiScrollDistance = 0f
    internal var emojiScrolling = false
    internal val scrollDuringEmojiDrag = object : Runnable {
        override fun run() {
            val drag = emojiDrag ?: return
            if (drag.edge == 0 || !emojiPanel.scrollGrid(drag.scrollStep(emojiPanel.gridOffset, d, SystemClock.uptimeMillis()))) return
            rebuildKeys()
            trackEmojiTouch(drag.x, drag.y)
            postOnAnimation(this)
        }
    }

    fun statisticsLetterHeight(): Float = (letterBottom - letterTop).coerceAtLeast(0f)

    internal val pressSounds = KeyboardPressSounds(context::playKeyboardKeySound)
    internal var typingPointer = -1
    internal var typingDownTime = 0L
    internal val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    internal var recentLetterAtDown = false
    internal var deferredLetterSwipe = false
    internal var lastLetterReleaseTime: Long? = null
    internal var cursorEnabledForTouch = false
    internal var cursorSelecting = false
    internal var trackpadSelectionStarted = false
    internal val spaceCursor = SpaceCursorGesture(resources.displayMetrics.densityDpi)
    internal fun stepCursor(steps: Int) {
        trackpadSelectionStarted = cursorSelecting
        if (cursorSelecting) selectByCursor(steps) else cursor(steps)
    }
    internal var seamLetter: KeyArea? = null
    internal var seamSpace: KeyArea? = null

    internal var tapNeighbor: Char? = null
        internal set
    internal var typingTapTime: Long? = null
        internal set
    internal var tapOptions: List<TypedLexicon.TapOption> = emptyList()
        internal set

    override fun onTouchEvent(e: MotionEvent): Boolean = routeKeyboardTouch(e)

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) cancelTouch()
    }
    override fun onDetachedFromWindow() { dismissKeyMenu(); letterLayer.reset(); cancelTouch(); cancelEmojiSearchMotion(); super.onDetachedFromWindow() }
    override fun performClick(): Boolean { super.performClick(); return true }
    private val keyAccessibility = object : androidx.customview.widget.ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val index = keys.indexOf(hitKey(x, y))
            return if (index >= 0) index else INVALID_ID
        }

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            keys.indices.forEach { virtualViewIds.add(it) }
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
            val key = keys.getOrNull(id)
            if (key == null) {
                node.contentDescription = ""
                node.setBoundsInParent(Rect())
                return
            }
            node.setBoundsInParent(Rect().also { key.rect.roundOut(it) })
            node.className = "android.widget.Button"
            node.contentDescription = keyAccessibilityLabel(key.value)
            node.isClickable = true
            node.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!emoji && key.value == TABLET_CAPS_LOCK) node.isSelected = capsLocked
            val holdLabel = when {
                emoji -> {
                    if (emojiPanel.isTab(key.value)) node.isSelected = emojiPanel.isSelected(key.value)
                    if (emojiPanel.canScroll(key.value, 1)) node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    if (emojiPanel.canScroll(key.value, -1)) node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    when {
                        key.value == KeyboardEmojiPanel.FAVORITES_TAB -> "Настройки эмодзи"
                        emojiHistoryAllowed && emojiPanel.canPin(key.value) -> {
                            val pinned = emojiPanel.isPinned(key.value)
                            if (pinned) node.stateDescription = "Закреплено"
                            context.getString(R.string.keyboard_emoji_actions)
                        }
                        else -> null
                    }
                }
                key.value == "⇧" -> {
                    node.isSelected = capsLocked
                    node.stateDescription = when {
                        capsLocked -> "Caps Lock"
                        upper -> "Заглавная буква"
                        else -> null
                    }
                    "Caps Lock"
                }
                holdsEmoji(key.value) -> "Открыть эмодзи"
                symbolVariants(key) != null -> "Дополнительные символы"
                else -> null
            }
            if (holdLabel != null) {
                node.isLongClickable = true
                node.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    AccessibilityNodeInfo.ACTION_LONG_CLICK, holdLabel))
            }
            if (key.value == "⌫" && !emojiSearching && canClearAll()) node.addAction(
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    R.id.keyboard_clear_all, "Очистить всё"))
        }

        override fun onPerformActionForVirtualView(id: Int, actionId: Int, arguments: Bundle?): Boolean {
            val key = keys.getOrNull(id) ?: return false
            return when (actionId) {
                AccessibilityNodeInfo.ACTION_CLICK -> { activate(key.value); true }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> when {
                    emoji && key.value == KeyboardEmojiPanel.FAVORITES_TAB -> { openEmojiSettings(); true }
                    emoji -> showEmojiActions(key)
                    key.value == "⇧" -> onShiftHold()
                    holdsEmoji(key.value) -> { activate("Эмодзи"); true }
                    else -> showSymbolAlternates(key)
                }
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    if (!emoji || !emojiPanel.scroll(key.value, if (actionId == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1))
                        return false
                    rebuild()
                    true
                }
                R.id.keyboard_clear_all -> key.value == "⌫" && !emojiSearching && repeatDelete.clearFromAccessibility()
                else -> false
            }
        }
    }

    init { androidx.core.view.ViewCompat.setAccessibilityDelegate(this, keyAccessibility) }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        keyAccessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    internal fun rebuildKeys() {
        val focused = keyAccessibility.accessibilityFocusedVirtualViewId
        val focusedKey = keys.getOrNull(focused)?.value
        letterLayer.reset()
        utilityKey = KeyboardUtilityKey.read(Appearance.prefs(context))
        layoutKeys()
        if (focusedKey != null && focusedKey != keys.getOrNull(focused)?.value) {
            accessibilityNodeProvider?.performAction(focused, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null)
        }
        keyAccessibility.invalidateRoot()
    }
}
