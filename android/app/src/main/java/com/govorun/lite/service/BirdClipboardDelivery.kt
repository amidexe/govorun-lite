package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.Toast
import com.govorun.lite.R
import com.govorun.lite.model.settings.BirdClipboardMode
import com.govorun.lite.settings.BirdClipboardPreferences
import com.govorun.lite.util.DictationSurfaceSettings

/** Publishes a finished clipboard dictation or recovers the uninserted tail. */
internal class BirdClipboardDelivery(
    private val service: AccessibilityService,
    private val activeEditor: () -> EditorInfo?,
    private val mode: BirdClipboardMode,
) {
    val clipboardOnly get() = mode == BirdClipboardMode.COPY_ONLY
    val usesClipboardPaste get() = mode == BirdClipboardMode.INSERT_AND_COPY && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    private val sourceWindow: Pair<Int, String?>?
    private val safeAtStart: Boolean
    private val pending = StringBuilder()
    private var clipboardWrittenForPaste = false
    var hasUninsertedTail = false
        private set

    init {
        val root = service.rootInActiveWindow
        sourceWindow = root?.windowIdentity()
        safeAtStart = isSafeContext(root)
    }

    fun canCopy(): Boolean {
        val enabled = BirdClipboardPreferences.mode(service) == mode &&
            (mode != BirdClipboardMode.INSERT || BirdClipboardPreferences.isEnabled(service))
        if (!safeAtStart || !enabled || !DictationSurfaceSettings.canShowFloatingBird(service)) return false
        val root = service.rootInActiveWindow
        if (clipboardOnly && (sourceWindow == null || sourceWindow != root?.windowIdentity())) return false
        return isSafeContext(root)
    }

    fun copyResult(text: String): Boolean =
        clipboardOnly && text.isNotEmpty() && canCopy() && write(text)

    /** Null leaves insertion to the existing accessibility fallback. */
    fun pasteInto(node: AccessibilityNodeInfo, text: String): Boolean? {
        if (!usesClipboardPaste || BirdRecordingStyle.sensitive(node) || !canCopy()) return null
        // A web editor can accept the action but receive an empty clipboard after user activation expires.
        if (generateSequence(node) { it.parent }.any { it.className?.toString() == WebView::class.java.name }) return null
        if (!copyDictationToClipboard(service, text, sensitive = true)) return null
        clipboardWrittenForPaste = true

        if (!node.refresh() || !node.isFocused || !node.isVisibleToUser || node.isPassword ||
            BirdRecordingStyle.sensitive(node) || service.rootInActiveWindow?.windowIdentity() != node.windowIdentity() ||
            !canCopy()
        ) return false
        // Some editors advertise paste only after there is text on the clipboard.
        if (AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE !in node.actionList) return null
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun record(text: String, inserted: Boolean, recoverOnFailure: Boolean = true) {
        val shouldCopy = mode == BirdClipboardMode.INSERT_AND_COPY || (!inserted && recoverOnFailure)
        if (text.isEmpty() || !shouldCopy || !canCopy()) return
        pending.append(TextInsertionPlan.prependSpaceIfNeeded(text, pending.lastOrNull()?.toString()))
        if (!inserted && recoverOnFailure) hasUninsertedTail = true
    }

    fun publish() {
        if (pending.isEmpty() || !canCopy()) return
        val text = pending.toString()
        pending.clear()
        hasUninsertedTail = false
        if (clipboardWrittenForPaste) notifyCopied() else write(text)
    }

    private fun write(text: String): Boolean {
        val copied = copyDictationToClipboard(service, text, sensitive = !clipboardOnly)
        if (copied) notifyCopied()
        return copied
    }

    private fun notifyCopied() {
        if (!clipboardOnly || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(service, R.string.bird_dictation_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun isSafeContext(root: AccessibilityNodeInfo?): Boolean {
        if (service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return false
        val app = root?.packageName?.toString()
        val node = if (root == null) service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            else root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (BirdRecordingStyle.sensitive(root) || BirdRecordingStyle.sensitive(node)) return false
        val editor = activeEditor()?.takeIf { app == null || it.packageName == app }
            ?: InputFieldFilter.editorInfoFromNode(node)
        return !InputFieldFilter.isPasswordField(editor)
    }

    private fun AccessibilityNodeInfo.windowIdentity() = windowId to packageName?.toString()
}


internal fun copyDictationToClipboard(context: Context, text: String, sensitive: Boolean = false): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    val clip = ClipData.newPlainText(context.getString(R.string.app_name), text)
    if (sensitive) clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    return attemptTextInsertion(insert = {
        clipboard.setPrimaryClip(clip)
        true
    })
}
