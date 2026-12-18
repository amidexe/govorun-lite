// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.IOException
import ru.govorun.keyboard.suggestions.*
import ru.govorun.swipecore.GestureInput
import ru.govorun.swipecore.PersonalWords

/** IME-wide personal model shared by tap typing, swipe, and kept dictation. */
object PersonalDictionary {
    internal class Profile(context: Context) {
        val storage = KeyboardPersonalModel(context.filesDir, context.noBackupFilesDir)
        val continuations = PersonalContinuations.open(storage)
        val feedback = PersonalTypedWords(storage.section(KeyboardPersonalModel.FEEDBACK))
        private val assets = context.assets
        val properNames = RussianProperNames(assets)
        private fun languageModel(language: String, section: String, alphabet: String) = lazy {
            val lexicon by lazy { TypingCompletionData.get(assets, language) }
            PersonalVocabulary(PersonalWords(storage.section(section), alphabet), language == "ru",
                savedSpelling = { spellings(language).contains(it) },
                learnedFromTyping = { feedback.learnedFromTyping(language, it) }) { word ->
                lexicon?.id(word) != null || language == "ru" && properNames.knows(word)
            }
        }
        private val russian = languageModel("ru", KeyboardPersonalModel.RUSSIAN, GestureInput.ALPHABET)
        private val english = languageModel("en", KeyboardPersonalModel.ENGLISH, GestureInput.ENGLISH_ALPHABET)
        private val russianSpellings = lazy {
            PersonalWords.forExactSpellings(storage.section(KeyboardPersonalModel.LITERALS_RU), GestureInput.ALPHABET) {
                PersonalSpellings.accepts(it, russian = true)
            }
        }
        private val englishSpellings = lazy {
            PersonalWords.forExactSpellings(storage.section(KeyboardPersonalModel.LITERALS_EN), GestureInput.ENGLISH_ALPHABET) {
                PersonalSpellings.accepts(it, russian = false)
            }
        }
        fun spellings(language: String) = if (language == "ru") russianSpellings.value else englishSpellings.value

        @Synchronized fun vocabulary(language: String): PersonalVocabulary = when (language) {
            "ru" -> russian.value
            "en" -> english.value
            else -> throw IllegalArgumentException("Unsupported personal dictionary language")
        }

        fun words(language: String) = vocabulary(language).words
        fun forget(language: String, word: String) {
            val memory = words(language)
            val exact = spellings(language)
            synchronized(memory) { synchronized(feedback) { synchronized(continuations) { synchronized(exact) {
                storage.transaction {
                    listOf(memory.stageForget(word)::run, feedback.stageForget(language, word),
                        continuations.stageForget(word), exact.stageForget(word)::run)
                }.forEach { publish -> publish() }
            } } } }
        }
        @Synchronized fun invalidatePendingLearning() {
            continuations.invalidatePendingLearning()
            feedback.invalidatePendingLearning()
            if (russianSpellings.isInitialized()) russianSpellings.value.invalidatePendingLearning()
            if (englishSpellings.isInitialized()) englishSpellings.value.invalidatePendingLearning()
            if (russian.isInitialized()) russian.value.words.invalidatePendingLearning()
            if (english.isInitialized()) english.value.words.invalidatePendingLearning()
        }
    }

    private var instance: Profile? = null
    private val maintenance = KeyboardWorkers.single("KeyboardDictionaryMaintenance")
    @Synchronized internal fun profile(context: Context) = instance ?: Profile(context.applicationContext).also { instance = it }
    fun memory(context: Context, language: String = "ru") = profile(context).words(language)

    internal fun restoreSuggestion(context: Context, word: String,
        execute: (() -> Unit) -> Unit = { maintenance.execute(it) }, complete: ((Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        val profile = profile(app)
        val generation = profile.feedback.generation()
        execute {
            val success = try {
                if (generation == profile.feedback.generation() && KeyboardLearning.ignored(app, word)) {
                    if (Appearance.prefs(app).getBoolean("learn_words", true)) {
                        val language = if (word.any { it.lowercaseChar() in 'а'..'я' || it.lowercaseChar() == 'ё' }) "ru" else "en"
                        val memory = profile.words(language)
                        val version = memory.resetGeneration()
                        // Also drop the old boost for words removed before reversible forgetting was introduced.
                        profile.forget(language, word)
                        if (memory.accepts(word)) memory.learnIfUnchanged(word, version)
                    }
                    if (generation == profile.feedback.generation()) KeyboardLearning.setHidden(app, word, hidden = false)
                }
                !KeyboardLearning.ignored(app, word)
            } catch (_: IOException) { false }
            if (complete != null) Handler(Looper.getMainLooper()).post { complete(success) }
        }
    }

    fun invalidatePendingLearning(context: Context) {
        profile(context).invalidatePendingLearning()
    }

    fun clear(context: Context, complete: (Boolean) -> Unit) {
        val app = context.applicationContext
        invalidatePendingLearning(app)
        maintenance.execute {
            val success = try {
                clearStoredModel(app)
                true
            } catch (_: IOException) { false }
            Handler(Looper.getMainLooper()).post { complete(success) }
        }
    }

    private fun clearStoredModel(context: Context) {
        val profile = profile(context)
        val ru = profile.words("ru")
        val en = profile.words("en")
        val feedback = profile.feedback
        val continuations = profile.continuations
        // Writers hold only their own component lock. Hold them together while resetting the store and invalidating cached entries.
        val ruSpellings = profile.spellings("ru")
        val enSpellings = profile.spellings("en")
        synchronized(ru) { synchronized(en) { synchronized(feedback) { synchronized(continuations) {
            synchronized(ruSpellings) { synchronized(enSpellings) {
            profile.storage.clear()
            ru.reload()
            en.reload()
            feedback.reload()
            continuations.reload()
            ruSpellings.reload()
            enSpellings.reload()
        } } } } } }
    }
}
