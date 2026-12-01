package com.govorun.lite.service

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import com.govorun.lite.stylization.DictationAppExclusions
import com.govorun.lite.stylization.DictationAppRules
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.stylization.StylizationStylePreferences
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.RecordingModePrefs
import ru.govorun.keyboard.isKeyboardToolTextField

/** Automatic style and target application captured at the start of a recording. */
internal data class BirdRecordingStyle(val app: String, val automaticServer: StylizationServerMode?) {
    val enabled get() = automaticServer != null

    companion object {
        fun sensitive(target: AccessibilityNodeInfo?) = target?.isPassword == true ||
            Build.VERSION.SDK_INT >= 34 && target?.isAccessibilityDataSensitive == true

        fun start(context: Context, editor: EditorInfo?, held: Boolean = false): BirdRecordingStyle? {
            if (editor == null || !isKeyboardToolTextField(editor) || !ManualTextStyles.available(context)) return null
            val server = StylizationServerPreferences.mode(context)
            val enabled = if (server == StylizationServerMode.SELF_HOSTED) StylizationServerPreferences.stylizationEnabled(context)
                else Prefs.isStylizationEnabled(context)
            val automatic = enabled && !(held && RecordingModePrefs.isHoldPlain(context)) &&
                !DictationAppExclusions.excludes(context, editor, StylizationStylePreferences.autoImprovementExclusions(context))
            return BirdRecordingStyle(DictationAppRules.target(context, editor), server.takeIf { automatic })
        }
    }
}
