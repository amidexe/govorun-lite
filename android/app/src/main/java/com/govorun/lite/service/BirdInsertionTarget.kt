package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import ru.govorun.keyboard.isKeyboardToolTextField

/** The live editor in the foreground application, including Android 12's node-only path. */
internal class BirdInsertionTarget private constructor(
    val node: AccessibilityNodeInfo?,
    val info: EditorInfo,
    private val window: Int,
) {
    val password get() = InputFieldFilter.isPasswordField(info) || node?.isPassword == true
    val allowsProcessing get() = !password && !BirdRecordingStyle.sensitive(node) && isKeyboardToolTextField(info)

    fun matches(other: BirdInsertionTarget?): Boolean {
        if (other == null || other.window != window || other.info.packageName != info.packageName) return false
        return if (node != null) node == other.node else info.fieldId == other.info.fieldId
    }

    companion object {
        fun current(service: AccessibilityService, liveInfo: EditorInfo?): BirdInsertionTarget? {
            val root = service.rootInActiveWindow ?: return null
            val app = root.packageName?.toString() ?: return null
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf {
                it.isEditable && it.refresh() && it.isFocused && it.isVisibleToUser &&
                    it.windowId == root.windowId && it.packageName?.toString() == app
            }
            val info = liveInfo?.takeIf { it.packageName == app }
                ?: InputFieldFilter.editorInfoFromNode(node) ?: return null
            return BirdInsertionTarget(node, info, root.windowId)
        }
    }
}
