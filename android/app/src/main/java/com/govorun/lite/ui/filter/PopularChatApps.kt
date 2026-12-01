package com.govorun.lite.ui.filter

import android.content.Context
import com.govorun.lite.stylization.*

private val popularChatPackages = setOf(
    "com.yandex.aliceapp", "com.sdkit.search.app", "com.openai.chatgpt", "com.anthropic.claude",
    "com.deepseek.chat", "com.moonshot.kimichat", "com.tongyi.intl", "ai.x.grok",
    "ai.perplexity.app.android", "com.poe.android", DictationAppExclusions.GEMINI,
)

internal fun installedPopularChats(apps: List<AppRuleItem>): Set<String> =
    apps.filter { it.installed && it.packageName in popularChatPackages }.map { it.packageName }.toSet()

internal fun appRuleNames(apps: List<AppRuleItem>, ids: Set<String>): List<String> =
    apps.filter { it.packageName in ids }.map { it.label }

internal fun manualRules(context: Context): Map<String, String?> {
    val named = if (ManualTextStyles.usesOwnServer(context)) DictationAppRules.ownPrompts(context)
        else StylizationStylePreferences.appProfiles(context).mapValues { it.value.styleValue }
    return named + DictationAppRules.individualOff(context).associateWith { "off" }
}
