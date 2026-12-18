package ru.govorun.keyboard

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import ru.govorun.keyboard.ui.KeyboardPreferences

internal const val KEY_VIBRATION = "vibration"
internal const val KEY_DICTATION_VIBRATION = "dictation_vibration"

private const val SYSTEM_KEYBOARD_VIBRATION = "keyboard_vibration_enabled"
private const val SYSTEM_KEYBOARD_VIBRATION_INTENSITY = "keyboard_vibration_intensity"
private const val SYSTEM_TOUCH_VIBRATION_INTENSITY = "haptic_feedback_intensity"
// Android 16+ uses this platform value for IME feedback. It is absent from the public SDK stubs.
private const val USAGE_IME_FEEDBACK = 0x52

internal fun SharedPreferences.keyboardVibrationEnabled() = getInt(KEY_VIBRATION, 0) > 0
internal fun SharedPreferences.keyboardDictationVibrationEnabled() = getBoolean(KEY_DICTATION_VIBRATION, true)

internal enum class KeyboardVibrationBlock { DEVICE, KEYS }

internal fun Context.keyboardVibrationBlock(): KeyboardVibrationBlock? {
    if (readVibrationSetting("vibrate_on") == 0) return KeyboardVibrationBlock.DEVICE
    val keyboardVibration = systemKeyboardVibration()
    val keysOff = if (keyboardVibration != null) {
        keyboardVibration == 0
    } else {
        readVibrationSetting(Settings.System.HAPTIC_FEEDBACK_ENABLED) == 0 ||
            readVibrationSetting(SYSTEM_TOUCH_VIBRATION_INTENSITY) == 0
    }
    return if (keysOff) KeyboardVibrationBlock.KEYS else null
}

private fun Context.systemKeyboardVibration(): Int? {
    if (Build.VERSION.SDK_INT < 36) return null
    if (Build.VERSION.SDK_INT >= 37) {
        // Android devices with a slider use its value independently of the legacy toggle.
        val slider = resources.getIdentifier("config_keyboardVibrationSettingsIntensitySupported", "bool", "android")
        if (slider != 0 && resources.getBoolean(slider)) {
            return readVibrationSetting(SYSTEM_KEYBOARD_VIBRATION_INTENSITY) ?: 1
        }
    }
    return readVibrationSetting(SYSTEM_KEYBOARD_VIBRATION)
}

private fun Context.readVibrationSetting(name: String): Int? = try {
    Settings.System.getInt(contentResolver, name, -1).takeIf { it >= 0 }
} catch (_: SecurityException) {
    null
}

enum class KeyboardDictationHaptic(internal val type: Int, internal val effect: Int, internal val double: Boolean) {
    START(HapticFeedbackConstants.KEYBOARD_PRESS, VibrationEffect.EFFECT_CLICK, false),
    CONFIRM(HapticFeedbackConstants.CONFIRM, VibrationEffect.EFFECT_CLICK, true),
    REJECT(HapticFeedbackConstants.REJECT, VibrationEffect.EFFECT_TICK, true),
}

internal class KeyboardPressSounds(private val play: (String) -> Unit) {
    private var soundedOnDown: String? = null

    fun down(value: String?) {
        soundedOnDown = value?.takeIf {
            it == "Пробел" || it == "⌫" || it == "↵" || it.singleOrNull()?.isLetterOrDigit() == true
        }
        soundedOnDown?.let(play)
    }

    fun activate(value: String) {
        val spaceSwipe = soundedOnDown == "Пробел" && (value == "Язык" || value == "АБВ")
        val alreadyPlayed = soundedOnDown != null && (value.length == 1 || value == "Пробел" || spaceSwipe)
        soundedOnDown = null
        if (!alreadyPlayed) play(value)
    }

    fun cancel() {
        soundedOnDown = null
    }
}

internal inline fun allowsKeyboardSound(ringerMode: Int, interruptionFilter: () -> Int?): Boolean =
    ringerMode == AudioManager.RINGER_MODE_NORMAL && when (interruptionFilter()) {
        NotificationManager.INTERRUPTION_FILTER_NONE,
        NotificationManager.INTERRUPTION_FILTER_ALARMS,
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> false
        else -> true
    }

internal fun Context.playKeyboardKeySound(value: String) {
    if (!Appearance.prefs(this).getBoolean(KeyboardPreferences.SOUND, false)) return
    val audio = getSystemService(AudioManager::class.java) ?: return
    if (!allowsKeyboardSound(audio.ringerMode) {
        getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
    }) return
    val effect = when (value) {
        "⌫" -> AudioManager.FX_KEYPRESS_DELETE
        "↵" -> AudioManager.FX_KEYPRESS_RETURN
        "Пробел" -> AudioManager.FX_KEYPRESS_SPACEBAR
        else -> AudioManager.FX_KEYPRESS_STANDARD
    }
    // The overload with a volume is intended for apps with their own key sound switch.
    audio.playSoundEffect(effect, -1f)
}

internal fun View.performKeyboardHaptic(effect: Int = HapticFeedbackConstants.KEYBOARD_PRESS) {
    if (!Appearance.prefs(context).keyboardVibrationEnabled()) return
    // In an IME window Android applies the keyboard vibration settings to this effect.
    performHapticFeedback(effect)
}

internal fun View.performTrackpadEntryHaptic() {
    if (Appearance.prefs(context).keyboardVibrationEnabled()) {
        playKeyboardHaptic(HapticFeedbackConstants.KEYBOARD_PRESS, VibrationEffect.EFFECT_CLICK)
    }
}

fun View.performKeyboardDictationHaptic(haptic: KeyboardDictationHaptic) {
    val prefs = Appearance.prefs(context)
    if (!prefs.keyboardDictationVibrationEnabled()) return
    playKeyboardHaptic(haptic.type, haptic.effect)
    if (haptic.double) postDelayed({
        if (prefs.keyboardDictationVibrationEnabled()) playKeyboardHaptic(haptic.type, haptic.effect)
    }, 120L)
}

private fun View.playKeyboardHaptic(type: Int, effect: Int) {
    if (!isShown || !isHapticFeedbackEnabled) return
    val keyboardVibration = context.systemKeyboardVibration()
    if (keyboardVibration != null) {
        if (keyboardVibration > 0) context.vibrateKeyboardEffect(effect, USAGE_IME_FEEDBACK)
        return
    }
    if (performHapticFeedback(type)) return
    if (Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
    context.vibrateKeyboardEffect(effect, VibrationAttributes.USAGE_TOUCH)
}

private fun Context.vibrateKeyboardEffect(effectId: Int, usage: Int) {
    val vibrator = getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
    if (!vibrator.hasVibrator()) return
    val effect = VibrationEffect.createPredefined(effectId)
    if (Build.VERSION.SDK_INT >= 33) {
        vibrator.vibrate(effect, VibrationAttributes.createForUsage(usage))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(effect, AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
    }
}
