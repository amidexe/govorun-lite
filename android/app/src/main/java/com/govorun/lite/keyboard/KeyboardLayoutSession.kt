package com.govorun.lite.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.govorun.lite.service.InputFieldFilter
import com.govorun.lite.util.StorageKeys.Key.LAST_ORDINARY_KEYBOARD_COMPACT
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.EmbeddedKeyboardLayout
import ru.govorun.keyboard.HardwareKeyboardMode

internal class KeyboardLayoutSession(
    private val context: Context,
    private val settings: () -> KeyboardSurfaceSettings,
) : EmbeddedKeyboardLayout {
    private var previousKind: EditorKind? = null
    private var previousSearchSetting = false
    private var manuallyChanged = false
    private var ordinaryCompact = false
    private var hardwareMode = HardwareKeyboardMode.SYSTEM
    private var hardwareCompact: Boolean? = null
    private var landscapeDefault: Boolean? = null
    private var landscapeOverride: Boolean? = null

    override fun onEditorStart(
        info: EditorInfo?,
        restarting: Boolean,
        compact: Boolean,
        hardwareMode: HardwareKeyboardMode,
        landscapeOpensCompact: Boolean?,
    ): Boolean {
        val kind = editorKind(info)
        val sameEditor = restarting && kind == previousKind
        previousKind = kind
        previousSearchSetting = settings().fullInSearch
        if (!sameEditor) manuallyChanged = false
        val ordinary = ordinaryLayout(compact, hardwareMode)
        ordinaryCompact = if (sameEditor) ordinary else preferredLayout(kind, ordinary)
        return applyLayout(kind, hardwareMode, landscapeOpensCompact, resetLandscape = !sameEditor)
    }

    override fun onPreferencesChanged(
        info: EditorInfo?,
        compact: Boolean,
        hardwareMode: HardwareKeyboardMode,
        landscapeOpensCompact: Boolean?,
    ): Boolean {
        val kind = editorKind(info)
        val enabled = settings().fullInSearch
        val changed = enabled != previousSearchSetting
        previousSearchSetting = enabled
        val ordinary = ordinaryLayout(compact, hardwareMode)
        ordinaryCompact = if (changed && !manuallyChanged) preferredLayout(kind, ordinary) else ordinary
        return applyLayout(kind, hardwareMode, landscapeOpensCompact)
    }

    override fun onManualChange(info: EditorInfo?, compact: Boolean) {
        if (landscapeDefault != null) {
            landscapeOverride = compact
            return
        }
        val kind = editorKind(info)
        if (hardwareMode != HardwareKeyboardMode.SYSTEM) {
            if (allowsCompact(kind)) hardwareCompact = compact
            return
        }
        ordinaryCompact = compact
        manuallyChanged = true
        if (kind == EditorKind.ORDINARY) {
            Appearance.prefs(context).edit().putBoolean(LAST_ORDINARY_KEYBOARD_COMPACT, compact).apply()
        }
    }

    private fun ordinaryLayout(compact: Boolean, mode: HardwareKeyboardMode): Boolean =
        if (landscapeDefault == null && mode == HardwareKeyboardMode.SYSTEM && hardwareMode == HardwareKeyboardMode.SYSTEM) compact
        else ordinaryCompact

    private fun applyLayout(
        kind: EditorKind,
        mode: HardwareKeyboardMode,
        landscapeOpensCompact: Boolean?,
        resetLandscape: Boolean = false,
    ): Boolean {
        if (hardwareMode != mode) {
            hardwareMode = mode
            hardwareCompact = null
        }
        val start = landscapeOpensCompact?.takeIf { allowsCompact(kind) && (it || mode == HardwareKeyboardMode.SYSTEM) }
        if (landscapeDefault != start || resetLandscape) landscapeOverride = null
        landscapeDefault = start
        if (start != null) return landscapeOverride ?: start
        return when (mode) {
            HardwareKeyboardMode.SYSTEM -> ordinaryCompact
            else -> allowsCompact(kind) && (hardwareCompact ?: (mode == HardwareKeyboardMode.COMPACT))
        }
    }

    private fun allowsCompact(kind: EditorKind): Boolean = when (kind) {
        EditorKind.ORDINARY -> true
        EditorKind.SEARCH -> !settings().fullInSearch
        EditorKind.OTHER -> false
    }

    private fun preferredLayout(kind: EditorKind, compact: Boolean): Boolean = when {
        !settings().fullInSearch -> compact
        kind == EditorKind.ORDINARY -> Appearance.prefs(context)
            .getBoolean(LAST_ORDINARY_KEYBOARD_COMPACT, settings().lastOrdinaryCompact)
        else -> false
    }

    private fun editorKind(info: EditorInfo?): EditorKind = when {
        info == null || (info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT ||
            InputFieldFilter.isPasswordField(info) -> EditorKind.OTHER
        InputFieldFilter.isSearchField(info) -> EditorKind.SEARCH
        else -> EditorKind.ORDINARY
    }

    private enum class EditorKind { ORDINARY, SEARCH, OTHER }
}
