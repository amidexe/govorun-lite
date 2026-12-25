// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.widget.LinearLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.viewinterop.AndroidView
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardGeometry
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.TracePoint
import ru.govorun.keyboard.performKeyboardHaptic

// The IME and its settings share a process. Recheck the read-only appearance
// cache in the game process once on entry or return from pause.
@Suppress("DEPRECATION")
private fun readKeyboardAppearance(context: Context) =
    context.getSharedPreferences(Appearance.FILE, Context.MODE_MULTI_PROCESS)

@Composable
private fun keyboardPosition(): Pair<Modifier, Int> {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val width = LocalWindowInfo.current.containerSize.width
    val safe = WindowInsets.safeDrawing
    val left = safe.getLeft(density, direction)
    val right = safe.getRight(density, direction)
    val inset = KeyboardGeometry.centeredInset(width, left, right, view.resources)
    val nav = WindowInsets.navigationBars.getBottom(density)
    // The activity already consumes safeDrawing. Only reserve the difference
    // to the IME's system frame, plus the user's own bottom spacing.
    val (bottom, brush) = remember(view, configuration, nav) {
        val settings = readKeyboardAppearance(view.context)
        val resources = view.resources
        val frame = if (nav == 0) 0 else {
            // The system can use a taller taskbar frame for the IME on tablets.
            val id = resources.getIdentifier("input_method_navigation_bar_height", "dimen", "android")
            if (id != 0) resources.getDimensionPixelSize(id) else keyboardNavigationFrameHeight(resources)
        }
        val theme = settings.getString("color", null) ?: "dynamic"
        (maxOf(nav, frame) + keyboardExtraBottom(view)) to themeBrush(theme, Appearance.palette(view.context))
    }
    val position = with(density) {
        Modifier.background(brush).absolutePadding(
            left = ((inset ?: left) - left).toDp(),
            right = ((inset ?: right) - right).toDp(),
        )
    }
    return position to (bottom - safe.getBottom(density)).coerceAtLeast(0)
}

// Unlike the IME, this keyboard lives in an activity. Keep Back available
// everywhere except where a swipe can start on a letter at the screen edge.
private fun KeyboardSurface.protectSwipeStarts() {
    val edge = KeyboardGeometry.rowEdge(d, resources, number = false)
    val areas = keys.mapNotNull { key ->
        if (key.value.singleOrNull()?.isLetter() != true ||
            (key.rect.left > edge && key.rect.right < width - edge)
        ) return@mapNotNull null
        val area = Rect()
        key.rect.roundOut(area)
        if (key.rect.left <= edge) area.left = 0
        if (key.rect.right >= width - edge) area.right = width
        area
    }
    if (systemGestureExclusionRects != areas) systemGestureExclusionRects = areas
}

/** Single pointers use the keyboard's own swipe detector. Overlapping presses
 * are ordered by DOWN, even if the second thumb lifts first. No editor exists. */
@Composable
internal fun TrainingKeyboard(
    modifier: Modifier,
    strip: @Composable () -> Unit,
    targetStep: Int?,
    onContact: (Int) -> Unit,
    onCancelled: (Int, Long, Int, Boolean) -> Unit,
    onSwipe: (List<TracePoint>, Map<Char, FloatArray>) -> Unit,
    onTap: (TracePoint, Map<Char, FloatArray>, Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val delete by rememberUpdatedState(onDelete)
    val submit by rememberUpdatedState(onTap)
    val glide by rememberUpdatedState(onSwipe)
    val contact by rememberUpdatedState(onContact)
    val cancelled by rememberUpdatedState(onCancelled)
    val current by rememberUpdatedState(targetStep)
    val row by rememberUpdatedState(strip)
    val composition = rememberCompositionContext()
    val (position, bottom) = keyboardPosition()
    AndroidView(modifier = modifier.fillMaxWidth().then(position), factory = { viewContext ->
        var step: Int? = null
        var overlap = false
        var swiped = false
        var deleting = false
        var entering = false
        lateinit var keys: KeyboardSurface
        keys = KeyboardSurface(viewContext, action = {}, cursor = {}, startDeleteRepeat = { null },
            swipe = { trace ->
                if (!overlap && step != null && current == step) {
                    swiped = true
                    glide(trace, keys.letterBounds())
                }
            })
        keys.keyboardLayout = TrainingCatalog.profile.layout
        keys.loadSymbolRow(Appearance.prefs(viewContext))
        keys.practiceWordSwipes = true
        keys.onSwipeOverflow = { count, down, duration ->
            if (!overlap && step != null && current == step) {
                swiped = true
                cancelled(count, down, duration, true)
            }
        }
        keys.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> keys.protectSwipeStarts() }
        val touches = TrainingContacts(keys.touchSlop * 2f)
        fun cancel(stop: MotionEvent? = null) {
            if (step != null && step == current && !swiped && keys.swiping && keys.trace.isNotEmpty()) {
                val down = keys.trace.first().time.toLong()
                // Count a terminal batch, but never retain cancelled positions.
                val tail = stop?.let { it.historySize + 1 } ?: 0
                val count = keys.trace.size + tail
                val end = stop?.eventTime ?: keys.trace.last().time.toLong()
                cancelled(count.coerceAtMost(MAX_RECORDING_POINTS), down, (end - down).toInt(),
                    keys.traceOverflow || count > MAX_RECORDING_POINTS)
            }
            step = null
            deleting = false
            entering = false
            touches.reset()
            keys.cancelTouch()
            contact(0)
        }
        keys.setOnTouchListener { view, event ->
            val action = event.actionMasked
            val index = event.actionIndex
            if (action == MotionEvent.ACTION_DOWN) {
                step = current
                entering = false
                deleting = step != null && keys.keys.any { it.value == "⌫" && it.rect.contains(event.x, event.y) }
                overlap = false
                swiped = false
                touches.reset()
            }
            if (action == MotionEvent.ACTION_CANCEL || step != current) {
                cancel(event.takeIf { action == MotionEvent.ACTION_CANCEL })
            } else if (step != null && keys.swiping && event.pointerCount > 1) {
                // A second finger cannot take an established swipe away from its owner.
                keys.onTouchEvent(event)
                if (!keys.swiping) {
                    entering = false
                    touches.reset()
                    step = null
                    contact(0)
                }
                return@setOnTouchListener true
            } else if (event.pointerCount > 2) cancel()
            if (deleting) {
                if (event.pointerCount != 1 || !keys.keys.any { it.value == "⌫" && it.rect.contains(event.x, event.y) }) {
                    cancel()
                } else if (action == MotionEvent.ACTION_UP) {
                    keys.performKeyboardHaptic()
                    delete()
                    cancel()
                    view.performClick()
                }
                return@setOnTouchListener true
            }
            if (step != null) {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    for (j in 0 until event.historySize) {
                        touches.move(id, event.getHistoricalX(i,j), event.getHistoricalY(i,j), event.getHistoricalEventTime(j))
                    }
                    touches.move(id, event.getX(i), event.getY(i), event.eventTime)
                }
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    val x = event.getX(index)
                    val y = event.getY(index)
                    // Use the surface's horizontal edge tolerance, keeping
                    // the measured coordinates and the actual letter rows.
                    val key = keys.hitKey(x, y)
                    val letter = key?.value?.singleOrNull()?.isLetter() == true
                    if (keys.swiping || event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER) {
                        cancel()
                    } else if (action == MotionEvent.ACTION_DOWN && !letter &&
                        (y < keys.letterTop || y >= keys.letterBottom)) {
                        // Allow the same entry through the number row or space as in the editor.
                        // A press that never reaches a letter cannot submit a training tap.
                        entering = true
                        view.parent.requestDisallowInterceptTouchEvent(true)
                    } else if (!letter || entering ||
                        !touches.press(event.getPointerId(index), x, y, keys.normalized(x, y, event.eventTime))) {
                        cancel()
                    } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                        if (!overlap) keys.cancelTouch()
                        overlap = true
                        keys.down = key
                        keys.pressSounds.down(key?.value)
                        keys.performKeyboardHaptic()
                        keys.invalidate()
                    } else {
                        view.parent.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            if (step != null) {
                if (!overlap) {
                    keys.onTouchEvent(event)
                    if (action == MotionEvent.ACTION_DOWN) keys.handler.removeCallbacks(keys.alternate)
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                    touches.release(event.getPointerId(index)) { point ->
                        if (!swiped && step == current) submit(point,keys.letterBounds(),overlap)
                    }
                    if (overlap && touches.size == 0) {
                        keys.cancelTouch()
                        view.performClick()
                    }
                }
                val finished = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                contact(if (entering && !finished) 1 else touches.size)
                if (finished) entering = false
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.parent.requestDisallowInterceptTouchEvent(false)
            }
            true
        }
        val phrase = ComposeView(viewContext).apply {
            setParentCompositionContext(composition)
            setContent { row() }
        }
        object : KeyboardSwipePanel(viewContext) {
            override fun enteredFromStrip() {
                step = current
                overlap = false
                swiped = false
                deleting = false
                entering = true
                touches.reset()
                if (step == null) {
                    cancel()
                } else {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    contact(1)
                }
            }
        }.apply {
            addView(phrase, LinearLayout.LayoutParams(-1, keyboardStripHeight(resources)))
            attachKeys(phrase, keys)
        }
    }, update = { panel ->
        if (panel.paddingBottom != bottom) panel.setPadding(0, 0, 0, bottom)
    })
}
