// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.os.Process
import android.util.Log
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.PersonalDictionary

internal data class CorrectionData(val lexicon: TypedLexicon?,
    val vocabulary: PersonalVocabulary, val ranker: RussianCorrectionRanker?,
    val hyphens: RussianHyphens?, val cases: RussianCaseCompletions?, val feedback: PersonalTypedWords,
    val wordEnd: WordBoundaryLexicon?, val initial: InitialOmissions? = null)

/** Prepare the primary dictionary for a layout before it takes input. Only the worker builds contextual data. */
internal class TypingDictionaries(private val context: Context, private val worker: Executor,
    private val prepareFilter: () -> Unit) : AutoCloseable {
    private val loader = KeyboardWorkers.single("KeyboardDictionary", Process.THREAD_PRIORITY_DEFAULT)
    private val loads = ConcurrentHashMap<String, FutureTask<CorrectionData>>()
    private val primary = ConcurrentHashMap<String, CorrectionData>()
    private val corrections = ConcurrentHashMap<String, CorrectionData>()

    fun ready(language: String) = corrections[language]
    fun base(language: String) = primary[language]

    fun prefetch(language: String) {
        loads.computeIfAbsent(language) {
            FutureTask { primaryData(language).also { data -> primary[language] = data } }.also { load ->
                loader.execute(load)
                worker.execute { contextual(language) }
            }
        }
    }

    fun activate(language: String): CorrectionData? {
        base(language)?.let { return it }
        prefetch(language)
        val load = loads[language] ?: return null
        return try { load.get() }
        catch (_: CancellationException) { null }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); null }
        catch (error: ExecutionException) {
            loads.remove(language, load)
            Log.e("GovorunDictionary", "Cannot open the primary dictionary for $language", error.cause)
            null
        }
    }

    override fun close() { loader.shutdownNow(); loads.values.forEach { it.cancel(false) } }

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
        return CorrectionData(TypingCompletionData.get(context.assets, language), vocabulary, null, null, null,
            feedback, null, initial)
    }

    fun contextual(language: String): CorrectionData? {
        corrections[language]?.let { return it }
        val base = activate(language) ?: return null
        val lexicon = base.lexicon
        val ranker = if (language == "ru" && lexicon != null) sharedRanker { loadRanker(lexicon) } else null
        lexicon?.prepareAutomaticCorrections()
        val hyphens = if (language == "ru") TypingCompletionData.hyphens(context.assets) else null
        val cases = if (language == "ru") TypingCompletionData.cases(context.assets) else null
        val data = base.copy(ranker = ranker, hyphens = hyphens, cases = cases,
            wordEnd = lexicon?.let(::WordBoundaryLexicon))
        corrections[language] = data
        return data
    }

    private fun loadRanker(lexicon: TypedLexicon): RussianCorrectionRanker? = try {
        TypingCompletionData.context(context.assets)?.let { wordContext ->
            loadRussianCorrectionModel(lexicon, wordContext, TypingCompletionData.conversation(context.assets),
                TypingCompletionData.literalForms(context.assets)) { context.assets.open("keyboard/russian-$it") }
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
