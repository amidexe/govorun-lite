package com.govorun.lite.stylization

import ru.govorun.keyboard.GovorunLanguage

/** Supported content languages of the official service. Self-hosted models and prompts
 * are independent. The current API accepts mixed text without a language parameter. */
internal object OfficialStyleLanguages {
    val supported = listOf(GovorunLanguage.RUSSIAN, GovorunLanguage.ENGLISH)
    val description = supported.joinToString(", ") { it.nameRu.lowercase() }
}
