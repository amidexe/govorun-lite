package com.govorun.lite.stylization

import android.content.Context
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.officialStylizationAccessState
import com.govorun.lite.model.stylization.OfficialStylizationAccessState
import com.govorun.lite.model.stylization.StylizationRequestStyle
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.shared.SharedDictationRules
import com.govorun.lite.util.Prefs

internal data class ManualTextStyle(val id: String, val name: String, val selfHosted: Boolean = false) {
    val fixesErrors get() = id == ManualTextStyles.PROOFREAD
}

internal object ManualTextStyles {
    val PROOFREAD = StylizationRequestStyle.Proofread.apiId
    const val DICTATION = "dictation:current"

    fun defaults(context: Context): List<ManualTextStyle> = listOf(
        ManualTextStyle(DICTATION, context.getString(R.string.manual_edit_dictation_style)),
        ManualTextStyle(PROOFREAD, context.getString(R.string.manual_edit_fix)),
    ) + listOf(TextStyle.FORMAL, TextStyle.LIGHT, TextStyle.CONCISE).map {
        ManualTextStyle(it.apiId, context.getString(it.titleRes))
    }

    fun catalog(context: Context): List<ManualTextStyle> =
        if (usesOwnServer(context)) {
            val general = StylizationServerPreferences.resolvedPrompt(context, StylizationServerPreferences.GENERAL_STYLE)
            listOfNotNull(general?.let { ManualTextStyle(SelfHostedStylePresets.GENERAL_ID,
                context.getString(R.string.manual_edit_own_general_prompt), true) }) + SelfHostedStylePresets.list(context).map {
                ManualTextStyle(SelfHostedStylePresets.KEYBOARD_STYLE_PREFIX + it.id, it.name, true)
            }
        } else {
            defaults(context) + AndroidCustomStyleStorage(context).list().map { ManualTextStyle("custom:${it.id}", it.name) }
        }

    fun usesOwnServer(context: Context) =
        StylizationServerPreferences.mode(context) == StylizationServerMode.SELF_HOSTED

    fun minimum(context: Context) = if (usesOwnServer(context)) 1 else SharedDictationRules.minimumCharacters

    fun available(context: Context): Boolean {
        if (NetworkPolicy.activeRefusal(context) != null) return false
        if (usesOwnServer(context)) return StylizationServerPreferences.selfHostedRoute(context, manualEdit = true) != null &&
            StylizationServerPreferences.resolvedPrompt(context) != null
        val account = GovorunAccountRepository.state.value
        return account.onlineService.available && officialStylizationAccessState(account) == OfficialStylizationAccessState.READY &&
            Prefs.hasStylizationConsent(context, StylizationTerms.CURRENT_VERSION)
    }
}
