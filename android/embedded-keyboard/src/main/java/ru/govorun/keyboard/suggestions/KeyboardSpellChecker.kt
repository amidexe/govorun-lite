// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.service.textservice.SpellCheckerService
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import ru.govorun.keyboard.KeyboardService

/** Optional Android spelling provider. Input is checked locally and never used for learning. */
class KeyboardSpellChecker : SpellCheckerService() {
    override fun createSession(): Session = object : Session() {
        private var language = ""

        override fun onCreate() {
            language = locale.replace('_', '-').substringBefore('-')
        }

        override fun onGetSuggestions(textInfo: TextInfo, suggestionsLimit: Int): SuggestionsInfo =
            inlineDictionary()?.let { inspect(textInfo, it) } ?: result(textInfo)

        override fun onGetSuggestionsMultiple(
            textInfos: Array<out TextInfo>, suggestionsLimit: Int, sequentialWords: Boolean,
        ): Array<SuggestionsInfo> {
            val words = inlineDictionary() ?: return Array(textInfos.size) { result(textInfos[it]) }
            return Array(textInfos.size) { inspect(textInfos[it], words) }
        }

        // Mark a word only when a supported editor can defer its correction UI to the keyboard.
        private fun inlineDictionary(): SystemDictionaryWords.Language? {
            val keyboard = KeyboardService.instance ?: return null
            if (keyboard.inlineSpellingLanguage != language ||
                supportedAttributes and SuggestionsInfo.RESULT_ATTR_DONT_SHOW_UI_FOR_SUGGESTIONS == 0) return null
            return keyboard.systemDictionary.language(language)
        }

        private fun inspect(input: TextInfo, words: SystemDictionaryWords.Language): SuggestionsInfo {
            val word = input.text.orEmpty()
            val attributes = when {
                !isDictionaryWord(language, word) -> 0
                words.protects(word) || !isUnlistedWord(assets, language, word) -> SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
                else -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO or SuggestionsInfo.RESULT_ATTR_DONT_SHOW_UI_FOR_SUGGESTIONS
            }
            return result(input, attributes)
        }

        private fun result(input: TextInfo, attributes: Int = 0) =
            SuggestionsInfo(attributes, emptyArray(), input.cookie, input.sequence)
    }
}
