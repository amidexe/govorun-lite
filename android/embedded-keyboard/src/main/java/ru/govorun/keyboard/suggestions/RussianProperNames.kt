package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import android.text.InputType
import java.io.IOException
import java.util.Locale

internal fun isUnlistedRussianNameContext(word: String): Boolean =
    word.length in 3..24 && (word.first() in 'А'..'Я' || word.first() == 'Ё') &&
        word.drop(1).all { it in 'а'..'я' || it == 'ё' } && word.any { it.lowercaseChar() in "аеёиоуыэюя" }

/** Restores dictionary spelling after the normalized swipe search. Load on the decode worker. */
internal class RussianProperNames(private val assets: AssetManager) {
    private val forms = lazy {
        try {
            assets.open("keyboard/russian-proper-case.txt").bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith('#') }.toHashSet()
            }
        } catch (_: IOException) {
            emptySet()
        }
    }

    val isPrepared get() = forms.isInitialized()

    fun prepare(): Set<String> = forms.value

    fun formatter(language: String, inputType: Int): (String) -> String {
        if (language != "ru" || !supportsNames(inputType)) return { it }
        val known by lazy(LazyThreadSafetyMode.NONE) { prepare() }
        val dictionary = TypingCompletionData.get(assets)
        return { word ->
            if (word != word.lowercase(Locale.ROOT)) word
            else dictionary?.displayCase(word)
                ?: if (word in known) word.replaceFirstChar(Char::uppercase) else word
        }
    }

    fun knows(word: String): Boolean = TypedLexicon.key(word) in prepare()

    private fun supportsNames(type: Int): Boolean {
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
            else -> true
        }
    }
}
