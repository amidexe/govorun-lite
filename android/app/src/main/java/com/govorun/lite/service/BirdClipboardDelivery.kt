package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import com.govorun.lite.R
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.settings.BirdClipboardPreferences

/** Keeps the uninserted tail in memory until the recording has finished. */
internal class BirdClipboardDelivery(
    private val service: AccessibilityService,
    private val activeEditor: () -> EditorInfo?,
) {
    private val safeAtStart = isSafeContext()
    private val pending = StringBuilder()

    val hasPending get() = pending.isNotEmpty()

    fun canCopy(): Boolean = safeAtStart && BirdClipboardPreferences.isEnabled(service) &&
        DictationSurfaceSettings.canShowFloatingBird(service) && isSafeContext()

    fun enqueue(text: String) {
        if (text.isNotEmpty() && canCopy()) {
            pending.append(TextInsertionPlan.prependSpaceIfNeeded(text, pending.lastOrNull()?.toString()))
        }
    }

    fun publish() {
        if (!hasPending || !canCopy()) return
        val clipboard = service.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(service.getString(R.string.app_name), pending.toString())
        pending.clear()
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        val copied = attemptTextInsertion(insert = {
            clipboard.setPrimaryClip(clip)
            true
        })
        if (copied) {
            Toast.makeText(service, R.string.bird_dictation_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun isSafeContext(): Boolean {
        if (service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return false
        val root = service.rootInActiveWindow
        val app = root?.packageName?.toString()
        val node = if (root == null) service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            else root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (BirdRecordingStyle.sensitive(root) || BirdRecordingStyle.sensitive(node)) return false
        val editor = activeEditor()?.takeIf { app == null || it.packageName == app }
            ?: InputFieldFilter.editorInfoFromNode(node)
        return !InputFieldFilter.isPasswordField(editor)
    }
}
