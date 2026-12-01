package com.govorun.lite.stylization

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.view.inputmethod.EditorInfo
import java.util.WeakHashMap

internal object DictationAppExclusions {
    const val GEMINI = "com.google.android.apps.bard"
    private const val GOOGLE = "com.google.android.googlequicksearchbox"
    private const val GEMINI_EDITOR = "assistant_robin_input_collapsed_text_half_sheet"
    private val geminiEditors = WeakHashMap<EditorInfo, Boolean>()

    fun excludes(context: Context, editor: EditorInfo, packages: Set<String>): Boolean {
        if (editor.packageName in packages) return true
        if (editor.packageName != GOOGLE || GEMINI !in packages) return false
        if (editor.fieldName == "$GOOGLE:id/$GEMINI_EDITOR") return true
        if (editor.fieldId <= 0) return false
        // Resolve the installed version's resource once per focused editor. Numeric IDs change between releases.
        return synchronized(geminiEditors) {
            geminiEditors.getOrPut(editor) {
                try {
                    context.packageManager.getResourcesForApplication(GOOGLE).getResourceEntryName(editor.fieldId) == GEMINI_EDITOR
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                } catch (_: Resources.NotFoundException) {
                    false
                }
            }
        }
    }
}
