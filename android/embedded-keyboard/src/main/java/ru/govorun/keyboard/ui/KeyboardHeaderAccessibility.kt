// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import ru.govorun.keyboard.DictationTrigger
import ru.govorun.keyboard.KeyboardHeader

internal fun KeyboardHeader.voiceAccessibilityDelegate(): View.AccessibilityDelegate = object : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        if (recordingBar.bluetoothInput && phase == ru.govorun.keyboard.VoicePhase.LISTENING) {
            info.stateDescription = "Запись с микрофона Bluetooth-гарнитуры"
        }
        if (floatingDock.collapsed || canHold() || (canConfirm() && !heldRecording)) info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
                when {
                    floatingDock.collapsed -> "Развернуть плавающую панель"
                    canConfirm() -> "Завершить диктовку"
                    else -> "Начать диктовку"
                }))
        else info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        if (!floating && canHold()) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK, "Начать диктовку в режиме удержания",
        ))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            modeActionId(), if (compactMode) "Развернуть клавиатуру" else "Свернуть клавиатуру",
        ))
    }

    override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
        if (action == modeActionId()) {
            compact()
            return true
        }
        if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK && !floating && canHold()) {
            holdStart(DictationTrigger.SCREEN_HOLD)
            return true
        }
        return super.performAccessibilityAction(host, action, args)
    }
}
