// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.*
import android.os.*
import android.view.View
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.editor.canUseClipboard
import ru.govorun.keyboard.editor.pasteClipboard
import ru.govorun.keyboard.editor.warmTemplates
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardTemplateActivity
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

private fun KeyboardService.showToolPanel(view: View) {
    val pane = toolPane ?: android.widget.FrameLayout(this).apply {
        isClickable = true
        root.addView(this, LinearLayout.LayoutParams(-1, 0))
        toolPane = this
    }
    pane.removeAllViews()
    pane.addView(view, android.widget.FrameLayout.LayoutParams(-1, -1))
    pane.visibility = View.VISIBLE
    header.visibility = View.INVISIBLE
    surface.visibility = View.INVISIBLE
    header.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    pane.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
}

internal fun KeyboardService.closeToolPanel() {
    val pane = toolPane ?: return
    if (pane.visibility != View.VISIBLE) return
    clipboardPanel?.dismiss()
    clipboardPanel = null
    pane.removeAllViews()
    pane.visibility = View.GONE
    header.visibility = View.VISIBLE
    surface.visibility = View.VISIBLE
    header.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
}

internal fun KeyboardService.syncClipboard(palette: Palette? = null) {
    val available = canUseClipboard()
    // Re-check the incoming field while Android is switching input sessions.
    val info = currentInputEditorInfo
    val quickEnabled = Appearance.prefs(this).getBoolean(KeyboardClipboardPreferences.QUICK_PASTE, true)
    val previewAllowed = available && quickEnabled &&
        info != null && !isKeyboardPasswordInput(info.inputType) &&
        info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
    quickPaste.listen(previewAllowed)
    if (headerInitialized) {
        if (header.quickPasteEnabled != quickEnabled) {
            header.quickPasteEnabled = quickEnabled
            header.requestLayout()
        }
        header.quickPasteOffer = quickPaste.offer.takeIf { previewAllowed }
    }
    if (!available && clipboardPanel != null) closeToolPanel()
    if (palette != null) clipboardPanel?.updatePalette(palette)
    syncClipboardHistory()
}

internal fun KeyboardService.pasteQuickClip(timestamp: Long) {
    val offer = quickPaste.offer?.takeIf { it == timestamp } ?: return
    if (!canUseClipboard()) return
    if (!quickPaste.paste(offer, ::pasteClipboard)) {
        Toast.makeText(this, R.string.keyboard_clipboard_paste_failed, Toast.LENGTH_SHORT).show()
    }
}

internal fun KeyboardService.syncClipboardHistory() {
    val enabled = Appearance.prefs(this).getBoolean(CLIPBOARD_HISTORY, false)
    if (enabled || clipboardHistory.isInitialized()) clipboardHistory.value.listen(enabled)
}

internal fun KeyboardService.openClipboard() {
    if (!canUseClipboard()) return
    closeToolPanel()
    val connection = currentInputConnection ?: return
    val session = epoch
    val history = clipboardHistory.value
    history.listen(true)
    history.readCurrent()
    fun insertFromPanel(insert: () -> Boolean): Boolean {
        if (epoch != session || currentInputConnection !== connection || !insert()) {
            Toast.makeText(this, R.string.keyboard_clipboard_paste_failed, Toast.LENGTH_SHORT).show()
            return false
        }
        if (KeyboardClipboardPreferences.closeAfterPaste(Appearance.prefs(this))) closeToolPanel()
        else clipboardPanel?.historyChanged()
        return true
    }

    val panel = KeyboardClipboardPanel(
        this, history, { templates.current() },
        enableHistory = {
            if (epoch == session && canUseClipboard() && !history.enabled) {
                Appearance.prefs(this).edit().putBoolean(CLIPBOARD_HISTORY, true).apply()
                history.listen(true)
                history.readCurrent()
                clipboardPanel?.historyChanged()
            }
        },
        readCurrent = quickPaste::currentClip,
        pasteCurrent = { clip ->
            insertFromPanel { canUseClipboard() && quickPaste.pasteCurrent(clip, ::pasteClipboard) }
        },
        paste = { text ->
            insertFromPanel {
                pasteClipboard(text).also { inserted -> if (inserted) quickPaste.pastedFromHistory(text) }
            }
        },
        edit = ::editClipboardCard,
        pin = { texts -> updateTemplates(applied = { history.remove(texts.toSet()) }) { templates.pin(texts) } },
        unpin = { entries ->
            updateTemplates(applied = { history.restorePinned(entries.map(KeyboardTemplate::text)) }) {
                templates.remove(entries.mapTo(hashSetOf(), KeyboardTemplate::id))
            }
        },
        removeCards = { cards ->
            val recent = cards.mapTo(hashSetOf(), KeyboardClipboardPanel.Card::text)
            val ids = cards.mapNotNull { it.template?.id }.toSet()
            if (ids.isEmpty()) history.remove(recent)
            else updateTemplates(applied = { history.remove(recent) }) { templates.remove(ids) }
        },
        close = ::closeToolPanel,
    )
    clipboardPanel = panel
    panel.render()
    showToolPanel(panel.view)
    warmTemplates()
}

private fun KeyboardService.editClipboardCard(card: KeyboardClipboardPanel.Card?) {
    if (!canUseClipboard()) return
    val opened = when {
        card == null || card.template != null -> KeyboardTemplateActivity.open(this, card?.template) {
            clipboardPanel?.render()
        }
        else -> KeyboardTemplateActivity.editRecent(this, card.text) { value ->
            clipboardHistory.value.edit(card.text, value)
        }
    }
    if (!opened) Toast.makeText(this, R.string.keyboard_template_failed, Toast.LENGTH_SHORT).show()
}

internal fun KeyboardService.updateTemplates(applied: () -> Unit = {}, operation: () -> KeyboardTemplates.Save) {
    decodeWorker.execute {
        val outcome = runCatching(operation).getOrNull()
        main.post {
            loadingTemplates = false
            if (outcome == KeyboardTemplates.Save.SAVED) {
                applied()
                clipboardPanel?.render()
            } else if (visible) {
                val label = if (outcome == KeyboardTemplates.Save.FULL) R.string.keyboard_template_full else R.string.keyboard_template_failed
                Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
