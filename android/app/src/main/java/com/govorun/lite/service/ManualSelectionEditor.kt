package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import androidx.annotation.RequiresApi

/** A direct edit is bound to one editor, selection and exact text. */
@RequiresApi(33)
internal class ManualSelectionEditor(private val service: AccessibilityService) {
    data class Target(
        val node: AccessibilityNodeInfo,
        val packageName: String,
        val start: Int,
        val end: Int,
        val content: String,
    ) {
        val text get() = content.substring(start, end)
    }

    data class Edit(val target: Target, val result: String, val revised: String, val applied: Boolean = true,
                    val original: String = target.text) {
        val originalField get() = target.content.replaceRange(target.start, target.end, original)
    }

    fun capture(allowCursor: Boolean = false): Target? {
        val node = focused() ?: return null
        val method = service.inputMethod ?: return null
        val info = method.currentInputEditorInfo ?: return null
        if (!canEdit(node, info)) return null
        val ic = method.currentInputConnection ?: return null
        val surrounding = fullText(ic, node) ?: return null
        val a = minOf(surrounding.selectionStart, surrounding.selectionEnd)
        val b = maxOf(surrounding.selectionStart, surrounding.selectionEnd)
        if (a < 0 || b > surrounding.text.length || (a == b && !allowCursor)) return null
        return Target(node, info.packageName, a, b, surrounding.text.toString())
    }

    fun replace(target: Target, value: String): Edit? {
        val revised = target.content.replaceRange(target.start, target.end, value)
        if (revised.length >= FIELD_LIMIT) return null
        val connection = connection(target) ?: return null
        if (capture() != target) return null
        connection.commitText(value, 1, null)
        return Edit(target, value, revised).takeIf { intact(it) }
    }

    fun intact(edit: Edit): Boolean {
        val connection = connection(edit.target) ?: return false
        val surrounding = fullText(connection, edit.target.node) ?: return false
        return (if (edit.applied) edit.revised else edit.originalField).contentEquals(surrounding.text)
    }

    fun toggle(edit: Edit): Edit? {
        val target = edit.target
        if (!intact(edit)) return null
        val connection = connection(target) ?: return null
        val end = target.start + (if (edit.applied) edit.result.length else edit.original.length)
        connection.setSelection(target.start, end)
        val selected = fullText(connection, target.node) ?: return null
        val expected = if (edit.applied) edit.revised else edit.originalField
        if (selected.selectionStart != target.start || selected.selectionEnd != end ||
            !expected.contentEquals(selected.text)) return null
        connection.commitText(if (edit.applied) edit.original else edit.result, 1, null)
        return edit.copy(applied = !edit.applied).takeIf { intact(it) }
    }

    private fun fullText(
        connection: InputMethod.AccessibilityInputConnection,
        node: AccessibilityNodeInfo,
    ): SurroundingText? {
        val surrounding = connection.getSurroundingText(FIELD_LIMIT, FIELD_LIMIT, 0) ?: return null
        if (surrounding.text.length >= FIELD_LIMIT) return null
        if (surrounding.offset == 0) return surrounding
        // The default Android input connection returns an unknown offset.
        // Confirm it gave us the whole editor before trusting absolute ranges.
        if (surrounding.offset != -1 || !node.refresh()) return null
        val editorText = node.text ?: return null
        return surrounding.takeIf { editorText.toString().contentEquals(it.text) }
    }

    private fun connection(target: Target): InputMethod.AccessibilityInputConnection? {
        val node = focused()?.takeIf { it == target.node } ?: return null
        val method = service.inputMethod ?: return null
        val info = method.currentInputEditorInfo ?: return null
        return method.currentInputConnection.takeIf { target.packageName == info.packageName && canEdit(node, info) }
    }

    private fun focused() = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    private fun canEdit(node: AccessibilityNodeInfo, info: EditorInfo): Boolean =
        info.packageName != service.packageName && InputFieldFilter.canEditText(node, info)

    private companion object { const val FIELD_LIMIT = 24_000 }
}
