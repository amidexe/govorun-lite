// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.os.Process
import android.util.Log
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.PersonalDictionary

internal data class CorrectionData(val lexicon: TypedLexicon?,
    val vocabulary: PersonalVocabulary, val ranker: RussianCorrectionRanker?,
    val hyphens: RussianHyphens?, val cases: RussianCaseCompletions?, val feedback: PersonalTypedWords,
    val wordEnd: WordBoundaryLexicon?, val initial: InitialOmissions? = null, val yo: RussianYoSpellings? = null)

internal data class SuggestionData(val dictionary: TypedDictionary, val correction: CorrectionData)

/** Prepare suggestion data independently of the more expensive model for correcting committed words. */
internal class TypingDictionaries(private val context: Context,
    private val prepareFilter: () -> Unit) : AutoCloseable {
    private val loader = KeyboardWorkers.single("KeyboardDictionary", Process.THREAD_PRIORITY_DEFAULT)
    private val contextualLoader = KeyboardWorkers.single("KeyboardContextDictionary", Process.THREAD_PRIORITY_BACKGROUND)
    private val loads = ConcurrentHashMap<String, FutureTask<CorrectionData>>()
    private val primary = ConcurrentHashMap<String, CorrectionData>()
    private val suggestions = ConcurrentHashMap<String, SuggestionData>()
    private val corrections = ConcurrentHashMap<String, CorrectionData>()

    fun ready(language: String) = corrections[language]
    fun suggestWhenReady(language: String, ready: (SuggestionData) -> Unit, loaded: (SuggestionData) -> Unit) {
        val existing = readyForSuggestions(language)
        if (existing != null) {
            ready(existing)
        } else {
            // A prefix receives the same ranking when the dictionaries are still loading.
            prefetch(language)
            afterSuggestionPrefetch(language, loaded)
        }
    }

    fun readyForSuggestions(language: String) = suggestions[language]
    fun base(language: String) = primary[language]

    fun prefetch(language: String) {
        loads.computeIfAbsent(language) {
            FutureTask { primaryData(language).also { data -> primary[language] = data } }.also { load ->
                loader.execute(load)
                val suggestionLoad = FutureTask<SuggestionData?> {
                    awaitLoad(language, load)?.let { primary ->
                        suggestionData(language, primary).also { data -> suggestions[language] = data }
                    }
                }
                loader.execute(suggestionLoad)
                contextualLoader.execute {
                    val data = awaitLoad(language, suggestionLoad)?.correction
                    if (data == null) {
                        loads.remove(language, load)
                        return@execute
                    }
                    val lexicon = data.lexicon
                    val ranker = if (language == "ru" && lexicon != null) sharedRanker { loadRanker(lexicon) } else null
                    corrections[language] = data.copy(ranker = ranker, wordEnd = lexicon?.let(::WordBoundaryLexicon))
                    // This index affects search cost only. Waiters can use the model before it is built.
                    if (lexicon != null && !contextualLoader.isShutdown) {
                        contextualLoader.execute(lexicon::prepareSpellingPrefilter)
                        if (language == "ru") {
                            contextualLoader.execute { TypingCompletionData.prepareContextRanker(context.assets, lexicon) }
                        }
                    }
                }
            }
        }
    }

    fun afterPrefetch(language: String, onReady: (CorrectionData) -> Unit) {
        ready(language)?.let { onReady(it); return }
        contextualLoader.execute { ready(language)?.let(onReady) }
    }

    fun afterSuggestionPrefetch(language: String, onReady: (SuggestionData) -> Unit) {
        readyForSuggestions(language)?.let { onReady(it); return }
        loader.execute { readyForSuggestions(language)?.let(onReady) }
    }

    fun activate(language: String): CorrectionData? {
        base(language)?.let { return it }
        prefetch(language)
        val load = loads[language] ?: return null
        return awaitLoad(language, load)
    }

    private fun <T> awaitLoad(language: String, load: FutureTask<T>): T? {
        return try { load.get() }
        catch (_: CancellationException) { null }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); null }
        catch (error: ExecutionException) {
            Log.e("GovorunDictionary", "Cannot open typing data for $language", error.cause)
            null
        }
    }

    override fun close() {
        contextualLoader.shutdownNow()
        loader.shutdownNow()
        loads.values.forEach { it.cancel(false) }
    }

    private fun primaryData(language: String): CorrectionData {
        val profile = PersonalDictionary.profile(context)
        val vocabulary = profile.vocabulary(language)
        val feedback = profile.feedback
        try { feedback.prepare() } catch (error: IOException) {
            Log.w("GovorunDictionary", "Correction feedback unavailable", error)
        }
        prepareFilter()
        val initial = if (language == "ru") {
            try {
                context.assets.open("keyboard/russian-initial-omissions.bin").use { InitialOmissions(it.readBytes()) }
            } catch (error: IOException) {
                Log.w("GovorunDictionary", "Initial correction data unavailable", error)
                null
            } catch (error: IllegalArgumentException) {
                Log.w("GovorunDictionary", "Invalid initial correction data", error)
                null
            }
        } else null
        val lexicon = TypingCompletionData.get(context.assets, language)
        val yo = if (language == "ru") TypingCompletionData.yoSpellings(context.assets) else null
        return CorrectionData(lexicon, vocabulary, null, null, null, feedback, null, initial, yo)
    }

    private fun suggestionData(language: String, base: CorrectionData): SuggestionData {
        val assets = context.assets
        val russian = language == "ru"
        val hyphens = if (russian) TypingCompletionData.hyphens(assets).also { it.prepareTyping() } else null
        val wordContext = if (russian) TypingCompletionData.context(assets) else null
        val conversation = if (russian) TypingCompletionData.conversation(assets) else null
        val cases = if (russian) TypingCompletionData.cases(assets) else null
        val dictionary = TypedDictionary(context, language, base.lexicon, wordContext, conversation, hyphens, cases)
        return SuggestionData(dictionary, base.copy(hyphens = hyphens, cases = cases))
    }

    // Access the sparse n-grams and priors directly in the APK. Older compressed
    // asset packs and test fixtures use the same decoder with a stream fallback.
    private fun mapStandalone(): java.nio.ByteBuffer? = try {
        context.assets.openFd("keyboard/russian-standalone-correction.cws").use { asset ->
            if (asset.length !in 56L..13_000_000L) null else asset.createInputStream().use {
                it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
            }
        }
    } catch (_: IOException) {
        null
    }

    private fun loadRanker(lexicon: TypedLexicon): RussianCorrectionRanker? = try {
        TypingCompletionData.context(context.assets)?.let { wordContext ->
            loadRussianCorrectionModel(lexicon, wordContext, TypingCompletionData.conversation(context.assets),
                TypingCompletionData.literalForms(context.assets),
                TypingCompletionData.prepositions(context.assets),
                TypingCompletionData.boundaryGrammar(context.assets), mapStandalone()) { context.assets.open("keyboard/russian-$it") }
        }
    } catch (error: IOException) {
        Log.w("GovorunDictionary", "Russian correction model unavailable", error)
        null
    } catch (error: IllegalArgumentException) {
        Log.w("GovorunDictionary", "Russian correction model invalid", error)
        null
    }

    private companion object {
        private var russianRanker: RussianCorrectionRanker? = null

        // All services in this IME process use the same packaged lexicon and immutable ranker.
        @Synchronized fun sharedRanker(load: () -> RussianCorrectionRanker?): RussianCorrectionRanker? =
            russianRanker ?: load()?.also { russianRanker = it }
    }
}
