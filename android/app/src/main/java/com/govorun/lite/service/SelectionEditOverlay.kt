package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.ViewCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowClockwise
import com.adamglin.phosphoricons.regular.ArrowCounterClockwise
import com.govorun.lite.R
import com.govorun.lite.overlay.BUBBLE_BASE_DP
import com.govorun.lite.overlay.BubblePalette
import com.govorun.lite.overlay.BUBBLE_ICON_DP
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.util.Prefs
import com.govorun.lite.ui.StylizationActivity
import com.govorun.lite.ui.SettingsActivity
import com.govorun.lite.ui.textedit.ManualTextEditPanel
import com.govorun.lite.ui.textedit.ManualTextEditSession
import com.product.ui.ProductTokens
import kotlinx.coroutines.CoroutineScope
import kotlin.math.roundToInt

internal interface SelectionEditControls {
    fun onEditorEvent(event: AccessibilityEvent)
    fun refreshSelection()
    fun updatePosition()
    fun close()
}

@RequiresApi(33)
internal class SelectionEditInput(service: AccessibilityService, private val controls: () -> SelectionEditControls?) :
    InputMethod(service) {
    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        if (!restarting) controls()?.close()
        controls()?.refreshSelection()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
                                   candidatesStart: Int, candidatesEnd: Int) {
        controls()?.refreshSelection()
    }

    override fun onFinishInput() {
        controls()?.close()
        super.onFinishInput()
    }
}

@RequiresApi(33)
internal class SelectionEditOverlay(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val anchor: () -> View?,
) : SelectionEditControls {
    private val editor = ManualSelectionEditor(service)
    private val wm = service.getSystemService(WindowManager::class.java)
    private val slot = mutableIntStateOf(R.string.manual_edit_selected_action)
    private var appearance by mutableStateOf<SelectionButtonAppearance?>(null)
    private var appearanceContext: Context? = null
    private var enabled = false
    private var button: OverlayContent? = null
    private var buttonBounds = Rect()
    private var sheet: OverlayContent? = null
    private var session: ManualTextEditSession? = null
    private var selected: ManualSelectionEditor.Target? = null
    private var edit: ManualSelectionEditor.Edit? = null
    private var anchored = false

    override fun onEditorEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() == service.packageName) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> refreshSelection()
        }
    }

    override fun refreshSelection() {
        val anchorView = anchor()
        if (anchorView == null) {
            hideButton()
            return
        }
        enabled = Prefs.showsBirdSelectionEdit(service)
        if (!enabled) {
            close()
            return
        }
        anchored = true
        readAppearance(anchorView.context)
        edit = edit?.takeIf { runCatching { editor.intact(it) }.getOrDefault(false) }
        val next = capture()
        if (selected != next) session?.loseTarget()
        selected = next
        updatePosition()
    }

    private fun capture() = runCatching { editor.capture() }.getOrNull()

    override fun updatePosition() {
        val anchorView = anchor()
        if (anchorView == null) {
            if (anchored) clearSelection()
            return
        }
        if (!anchored) {
            refreshSelection()
            return
        }
        if (!enabled || sheet != null) return
        if (appearanceContext !== anchorView.context) readAppearance(anchorView.context)
        val scale = appearance?.scale ?: return
        val history = edit
        if (selected == null && history == null) {
            hideButton()
            return
        }
        val rect = Rect().apply {
            val point = IntArray(2).also(anchorView::getLocationOnScreen)
            set(point[0], point[1], point[0] + anchorView.width, point[1] + anchorView.height)
        }
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val area = Rect(metrics.bounds).apply { inset(bars.left, bars.top, bars.right, bars.bottom) }
        val side = maxOf(dp(48), dp((BUBBLE_BASE_DP * scale).roundToInt()))
        val x = if (rect.centerX() >= area.centerX()) rect.left - side else rect.right
        val y = rect.centerY() - side / 2
        if (x < area.left || x + side > area.right || y < area.top || y + side > area.bottom) {
            hideButton()
            return
        }
        slot.intValue = when {
            selected != null -> R.string.manual_edit_selected_action
            history?.applied == true -> R.string.manual_edit_undo
            else -> R.string.manual_edit_redo
        }
        val place = Rect(x, y, x + side, y + side)
        if (place == buttonBounds && button != null) return
        val params = window(side, side, Gravity.TOP or Gravity.LEFT).apply { this.x = x; this.y = y }
        val current = button
        if (current != null) {
            runCatching { wm.updateViewLayout(current.view, params) }
        } else {
            button = create(params) {
                appearance?.let { SelectionBirdButton(slot.intValue, it, ::tap) }
            }
        }
        buttonBounds.set(place)
    }

    private fun tap() {
        if (!enabled || anchor() == null) return
        val expected = selected
        if (expected == null) {
            edit = edit?.let { runCatching { editor.toggle(it) }.getOrNull() }
            updatePosition()
            return
        }
        if (capture() != expected || sheet != null) return
        val menu = menuPlacement() ?: return
        val active = ManualTextEditSession(service, scope, expected.text, expected.packageName) { result ->
            edit = runCatching { editor.replace(expected, result) }.getOrNull()
            if (edit != null) selected = null
            edit != null
        }
        session = active
        sheet = create(menu.window, service.getString(R.string.manual_edit_title)) {
            Box(Modifier.heightIn(max = (menu.height / service.resources.displayMetrics.density).dp)) {
                ManualTextEditPanel(
                    active, shared = false, close = { closeSheet() },
                    openNetwork = { refusal -> closeSheet(); SettingsActivity.openNetwork(service, refusal) },
                ) {
                    closeSheet()
                    service.startActivity(Intent(service, StylizationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
        if (sheet == null) closeSheet() else hideButton()
    }

    private data class MenuPlacement(val window: WindowManager.LayoutParams, val height: Int)

    private fun menuPlacement(): MenuPlacement? {
        val metrics = wm.currentWindowMetrics
        val screen = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val frame = Rect(screen).apply { inset(insets.left, insets.top, insets.right, insets.bottom) }
        val maxWidth = dp(ProductTokens.Size.TextEditMenuWidth.value.roundToInt())
        val maxHeight = dp(320)
        val ime = runCatching {
            service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                ?.let { Rect().also(it::getBoundsInScreen) }
        }.getOrNull()
        if (ime != null && ime.intersect(frame)) {
            listOf(
                Rect(frame.left, frame.top, frame.right, ime.top),
                Rect(frame.left, ime.bottom, frame.right, frame.bottom),
                Rect(frame.left, frame.top, ime.left, frame.bottom),
                Rect(ime.right, frame.top, frame.right, frame.bottom),
            ).filterNot(Rect::isEmpty).maxByOrNull {
                minOf(it.width(), maxWidth).toLong() * minOf(it.height(), maxHeight)
            }?.let(frame::set)
        }
        val gap = dp(8)
        frame.inset(gap, gap)
        if (frame.isEmpty) return null
        val width = minOf(maxWidth, frame.width())
        val above = (buttonBounds.top - gap - frame.top).coerceIn(0, frame.height())
        val below = (frame.bottom - buttonBounds.bottom - gap).coerceIn(0, frame.height())
        val preferredHeight = minOf(maxHeight, frame.height())
        val preferLeft = buttonBounds.centerX() >= frame.centerX()
        val sideX = (if (preferLeft) buttonBounds.left - gap - width else buttonBounds.right + gap)
            .takeIf { it in frame.left..frame.right - width && maxOf(above, below) < preferredHeight }
        val vertical = sideX == null && maxOf(above, below) >= minOf(preferredHeight, dp(144))
        val opensAbove = vertical && above >= below
        val height = if (vertical) minOf(preferredHeight, maxOf(above, below)) else preferredHeight
        val aligned = if (preferLeft) buttonBounds.right - width else buttonBounds.left
        val params = window(width, WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.LEFT or (if (opensAbove) Gravity.BOTTOM else Gravity.TOP)).apply {
            setFitInsetsTypes(0)
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            x = (sideX ?: aligned.coerceIn(frame.left, frame.right - width)) - screen.left
            y = when {
                opensAbove -> screen.bottom - minOf(frame.bottom, buttonBounds.top - gap)
                vertical -> maxOf(frame.top, buttonBounds.bottom + gap) - screen.top
                else -> (buttonBounds.centerY() - height / 2).coerceIn(frame.top, frame.bottom - height) - screen.top
            }
        }
        return MenuPlacement(params, height)
    }

    private fun clearSelection() {
        anchored = false
        selected = null
        edit = null
        session?.loseTarget()
        hideButton()
    }

    override fun close() {
        clearSelection()
        closeSheet(refresh = false)
    }

    private fun hideButton() {
        button?.dispose(wm)
        button = null
        buttonBounds.setEmpty()
    }

    private fun closeSheet(refresh: Boolean = true) {
        session?.close()
        session = null
        sheet?.dispose(wm)
        sheet = null
        if (refresh) updatePosition()
    }

    private fun create(
        params: WindowManager.LayoutParams,
        paneTitle: String? = null,
        content: @Composable () -> Unit,
    ): OverlayContent? {
        val owner = OverlayOwner()
        val view = ComposeView(service).apply {
            if (paneTitle != null) {
                ViewCompat.setAccessibilityPaneTitle(this, paneTitle)
                setOnTouchListener { _, event ->
                    (event.actionMasked == MotionEvent.ACTION_OUTSIDE).also { if (it) closeSheet() }
                }
            }
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent(content = content)
        }
        val window = OverlayContent(view, owner)
        if (runCatching { wm.addView(view, params) }.isSuccess) return window
        window.dispose(wm)
        return null
    }

    private fun window(w: Int, h: Int, position: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = position }

    private fun readAppearance(context: Context) {
        appearanceContext = context
        val palette = BubblePalette(context) {}
        palette.setBirdColor(Prefs.getBirdColor(service))
        palette.setIdleAlpha(Prefs.getBubbleAlpha(service))
        val fill = palette.basePaint.color
        val ink = palette.birdIconColors(fill)
        appearance = SelectionButtonAppearance(Prefs.getBubbleSize(service), Color(fill), Color(ink.tint),
            ink.outline?.let { Color(it) }, ManualTextStyles.usesOwnServer(service))
    }

    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).roundToInt()
}

private data class SelectionButtonAppearance(
    val scale: Float,
    val fill: Color,
    val ink: Color,
    val outline: Color?,
    val ownServer: Boolean,
)

@Composable
private fun SelectionBirdButton(label: Int, appearance: SelectionButtonAppearance, click: () -> Unit) {
    val description = stringResource(label)
    Box(
        Modifier.fillMaxSize().semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size((BUBBLE_BASE_DP * appearance.scale).dp).background(appearance.fill, CircleShape),
            contentAlignment = Alignment.Center) {
            appearance.outline?.let { outline ->
                SelectionBirdIcon(label, appearance, outline, Modifier.offset(x = (-1).dp))
                SelectionBirdIcon(label, appearance, outline, Modifier.offset(x = 1.dp))
                SelectionBirdIcon(label, appearance, outline, Modifier.offset(y = (-1).dp))
                SelectionBirdIcon(label, appearance, outline, Modifier.offset(y = 1.dp))
            }
            SelectionBirdIcon(label, appearance, appearance.ink)
        }
    }
}

@Composable
private fun SelectionBirdIcon(
    label: Int,
    appearance: SelectionButtonAppearance,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val sized = modifier.size((BUBBLE_ICON_DP * appearance.scale).dp)
    when (label) {
        R.string.manual_edit_undo -> Icon(PhosphorIcons.Regular.ArrowCounterClockwise, null, sized, tint)
        R.string.manual_edit_redo -> Icon(PhosphorIcons.Regular.ArrowClockwise, null, sized, tint)
        else -> {
            val glyph = if (appearance.ownServer) com.product.ui.R.drawable.ic_keyboard_text_own
                else com.product.ui.R.drawable.ic_keyboard_text_official
            Icon(painterResource(glyph), null, sized, tint)
        }
    }
}

private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val state = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = state.savedStateRegistry
    init {
        state.performRestore(null)
        lifecycle.currentState = Lifecycle.State.RESUMED
    }
}

private class OverlayContent(val view: ComposeView, private val owner: OverlayOwner) {
    fun dispose(manager: WindowManager) {
        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        if (view.isAttachedToWindow) runCatching { manager.removeViewImmediate(view) }
        view.disposeComposition()
    }
}
