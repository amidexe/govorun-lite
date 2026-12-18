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
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.focusedEditor(root.windowId, app)
            val info = liveInfo?.takeIf { it.packageName == app }
                ?: InputFieldFilter.editorInfoFromNode(node) ?: return null
            return BirdInsertionTarget(node, info, root.windowId)
        }

        private fun AccessibilityNodeInfo.focusedEditor(window: Int, app: String): AccessibilityNodeInfo? {
            if (isEditable) return takeIf { refresh() && isFocusedEditor(window, app) }

            // Some editors report input focus on a container while its editable child owns the caret.
            if (!refresh() || !belongsToEditorWindow(window, app)) return null
            val pending = ArrayDeque<AccessibilityNodeInfo>()
            pending.addLast(this)
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                if (!node.belongsToEditorWindow(window, app)) continue
                if (node.isFocusedEditor(window, app) && node.refresh() && node.isFocusedEditor(window, app)) {
                    return node
                }
                for (index in node.childCount - 1 downTo 0) {
                    node.getChild(index)?.let(pending::addLast)
                }
            }
            return null
        }

        private fun AccessibilityNodeInfo.isFocusedEditor(window: Int, app: String): Boolean =
            isEditable && isFocused && belongsToEditorWindow(window, app)

        private fun AccessibilityNodeInfo.belongsToEditorWindow(window: Int, app: String): Boolean =
            isVisibleToUser && windowId == window && packageName?.toString() == app
    }
}
