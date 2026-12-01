package com.govorun.lite.keyboard

import android.content.Context
import android.view.inputmethod.EditorInfo
import com.govorun.lite.stylization.DictationAppExclusions
import ru.govorun.keyboard.DictationTrigger
import ru.govorun.keyboard.isKeyboardToolTextField

internal fun allowsAutomaticStyle(context: Context, info: EditorInfo, excludedApps: Set<String>) =
    isKeyboardToolTextField(info) && !DictationAppExclusions.excludes(context, info, excludedApps)

internal fun KeyboardSurfaceSettings.automaticStyle(context: Context, info: EditorInfo, trigger: DictationTrigger): Boolean {
    val automatic = when (trigger) {
        DictationTrigger.SCREEN_HOLD -> screenHoldDictationStyling
        DictationTrigger.VOLUME_HOLD -> volumeHoldDictationStyling
        else -> automaticDictationStyling
    }
    return automatic && smartEditsAvailable && dictationStyleBlock == null && allowsAutomaticStyle(context, info, autoImprovementExclusions)
}
