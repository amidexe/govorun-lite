package com.govorun.lite.keyboard

import android.content.Context
import android.os.Bundle
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.officialStylizationAccessState
import com.govorun.lite.model.stylization.OfficialStylizationAccessState
import com.govorun.lite.stylization.ManualTextStyle
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.overlay.KeyboardBirdPreferences
import com.govorun.lite.util.KeyboardInputPrefs
import com.govorun.lite.stylization.StylizationStylePreferences
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.RecordingModePrefs
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import ru.govorun.keyboard.KeyboardEditStyle
import ru.govorun.keyboard.R as KeyboardR

internal fun defaultKeyboardEditingStyles(context: Context): List<KeyboardEditStyle> =
    ManualTextStyles.defaults(context).map { it.keyboardStyle(context) }

internal fun keyboardEditingStyles(context: Context): List<KeyboardEditStyle> {
    val defaultId = if (ManualTextStyles.usesOwnServer(context)) {
        val selected = StylizationServerPreferences.selectedStyle(context).removePrefix("custom:")
        com.govorun.lite.stylization.SelfHostedStylePresets.KEYBOARD_STYLE_PREFIX + selected
    } else StylizationStylePreferences.selectedValue(context).removePrefix("builtin:")
    return ManualTextStyles.catalog(context).sortedByDescending { it.id == defaultId }.map { it.keyboardStyle(context) }
}

private fun ManualTextStyle.keyboardStyle(context: Context): KeyboardEditStyle {
    val label = when {
        fixesErrors -> context.getString(KeyboardR.string.keyboard_proofread)
        id == ManualTextStyles.DICTATION -> context.getString(KeyboardR.string.keyboard_edit_dictation_style)
        else -> name
    }
    return KeyboardEditStyle(id, label, selfHosted)
}

internal data class KeyboardSurfaceSettings(
    val birdOnLeft: Boolean = false,
    val fullInSearch: Boolean = false,
    val lastOrdinaryCompact: Boolean = false,
    val compactOnVolumeHold: Boolean = false,
    val editStyles: List<KeyboardEditStyle> = emptyList(),
    val selfHostedEdits: Boolean = false,
    val defaultDictationStyleName: String? = null,
    val smartEditsAvailable: Boolean = false,
    val editNeedsSubscription: Boolean = false,
    val automaticDictationStyling: Boolean = false,
    val screenHoldDictationStyling: Boolean = false,
    val volumeHoldDictationStyling: Boolean = false,
    val dictationStyleBlock: String? = null,
    val editNetworkBlock: String? = null,
    val autoImprovementExclusions: Set<String> = emptySet(),
) {
    companion object {
        fun read(context: Context, includeEditStyles: Boolean = false): Bundle {
            return Bundle().apply {
                putBoolean("left", KeyboardBirdPreferences.onLeft(context))
                putBoolean("fullInSearch", KeyboardInputPrefs.fullKeyboardInSearch(context))
                putBoolean("compactOnVolumeHold", KeyboardInputPrefs.compactOnVolumeHold(context))
                putBoolean("lastCompact", KeyboardInputPrefs.lastOrdinaryCompact(context))
                val own = ManualTextStyles.usesOwnServer(context)
                if (includeEditStyles) {
                    putStyles(keyboardEditingStyles(context), own)
                    val available = smartEditsAvailable(context)
                    putBoolean("smartEditsAvailable", available)
                    putBoolean("editNeedsSubscription", editNeedsSubscription(context))
                    val enabled = if (own) StylizationServerPreferences.stylizationEnabled(context)
                        else Prefs.isStylizationEnabled(context)
                    val networkBlock = when (com.govorun.lite.network.NetworkPolicy.activeRefusal(context)) {
                        com.govorun.lite.network.NetworkRefusal.OFFLINE -> context.getString(KeyboardR.string.keyboard_style_offline)
                        com.govorun.lite.network.NetworkRefusal.ROAMING -> com.govorun.lite.account.networkRefusalMessage(com.govorun.lite.network.NetworkRefusal.ROAMING)
                        null -> null
                    }
                    putString("editNetworkBlock", networkBlock)
                    val block = when {
                        networkBlock != null -> networkBlock
                        !available -> context.getString(KeyboardR.string.keyboard_style_check_settings)
                        else -> null
                    }
                    putString("dictationStyleBlock", block)
                    val styling = enabled && (!own || available)
                    if (styling) putStringArray("autoImprovementExclusions",
                        StylizationStylePreferences.autoImprovementExclusions(context).toTypedArray())
                    putBoolean("automaticDictationStyling", styling)
                    val heldStyling = styling && !RecordingModePrefs.isHoldPlain(context)
                    putBoolean("screenHoldDictationStyling", heldStyling)
                    putBoolean("volumeHoldDictationStyling", heldStyling)
                    val name = if (own) StylizationServerPreferences.resolvedPrompt(context)?.displayName(context)
                        else StylizationStylePreferences.resolve(context, null).displayName(context)
                    putString("defaultDictationStyleName", name)
                } else putBoolean("selfHostedStyles", own)
            }
        }

        internal fun smartEditsAvailable(context: Context) = ManualTextStyles.available(context)

        internal fun editNeedsSubscription(context: Context): Boolean {
            if (StylizationServerPreferences.mode(context) == StylizationServerMode.SELF_HOSTED) return false
            return when (officialStylizationAccessState(GovorunAccountRepository.state.value)) {
                OfficialStylizationAccessState.SIGN_IN_REQUIRED,
                OfficialStylizationAccessState.ENTITLEMENT_REQUIRED -> true
                else -> false
            }
        }

        fun decode(data: Bundle) = KeyboardSurfaceSettings(
            data.getBoolean("left"),
            data.getBoolean("fullInSearch"),
            data.getBoolean("lastCompact"),
            data.getBoolean("compactOnVolumeHold"),
            data.readStyles(),
            data.getBoolean("selfHostedStyles"),
            data.getString("defaultDictationStyleName"),
            data.getBoolean("smartEditsAvailable"),
            data.getBoolean("editNeedsSubscription"),
            data.getBoolean("automaticDictationStyling"),
            data.getBoolean("screenHoldDictationStyling"),
            data.getBoolean("volumeHoldDictationStyling"),
            dictationStyleBlock = data.getString("dictationStyleBlock"),
            editNetworkBlock = data.getString("editNetworkBlock"),
            autoImprovementExclusions = data.getStringArray("autoImprovementExclusions")?.toSet().orEmpty(),
        )

    }
}

internal fun Bundle.putStyles(styles: List<KeyboardEditStyle>, selfHosted: Boolean) {
    putStringArray("styleIds", styles.map(KeyboardEditStyle::id).toTypedArray())
    putStringArray("styleNames", styles.map(KeyboardEditStyle::name).toTypedArray())
    putBoolean("selfHostedStyles", selfHosted)
}

internal fun Bundle.readStyles(): List<KeyboardEditStyle> {
    val selfHosted = getBoolean("selfHostedStyles")
    return getStringArray("styleIds").orEmpty().zip(getStringArray("styleNames").orEmpty()) { id, name ->
        KeyboardEditStyle(id, name, selfHosted)
    }
}
