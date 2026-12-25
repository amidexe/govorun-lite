// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import java.util.Locale
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.showNotice

internal fun isDictionaryWord(language: String, word: String): Boolean {
    val alphabet = when (language) {
        "ru" -> 'а'..'я'
        "en" -> 'a'..'z'
        else -> return false
    }
    return word.length in 2..32 && TypedLexicon.key(word).all { it in alphabet }
}

internal fun isUnlistedWord(assets: AssetManager, language: String, word: String, minimumLength: Int = 3): Boolean {
    if (word.length < minimumLength || !isDictionaryWord(language, word) || word.none(Char::isLowerCase)) return false
    val lexicon = TypingCompletionData.get(assets, language) ?: return false
    if (lexicon.contextId(word) != null) return false
    return language != "ru" || TypingCompletionData.literalForms(assets)?.protects(TypedLexicon.key(word)) == false
}

internal fun KeyboardService.savesNewWordsToAndroid() =
    canUseSystemDictionary() && KeyboardPreferences.saveNewWordsToAndroid(Appearance.prefs(this))

internal fun KeyboardService.saveSystemDictionaryWord(language: String, word: String) {
    val editor = captureEditor() ?: return
    val currentRevision = revision
    val locale = if (language == "ru") Locale.forLanguageTag("ru-RU") else Locale.US
    systemDictionary.addWord(this, word, locale) { added ->
        if (ownsEditor(editor) && revision == currentRevision) {
            val text = if (added) R.string.keyboard_dictionary_added else R.string.keyboard_dictionary_add_failed
            header.showNotice(getString(text))
        }
    }
}
