// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.ui.WordSuggestionMode

// Allow brief IME transitions and quick app switches to reuse the loaded model.
private const val HIDDEN_MODEL_GRACE_MS = 6_000L
private const val CONTEXTUAL_SUGGESTION_WINDOW_MS = 64L
private const val SHORT_PREFIX_SUGGESTION_WINDOW_MS = 48L
private const val FIRST_LETTER_KEY_WINDOW_MS = 40L
private const val FIRST_LETTER_WORK_WINDOW_MS = 26L
private const val SHORT_PREFIX_KEY_WINDOW_MS = 50L
private const val SECOND_LETTER_CONTEXT_REUSE_WINDOW_MS = 8L

internal fun eligibleContextualWords(predicted: List<String>, lexicon: TypedLexicon, eligible: (String) -> Boolean) =
    predicted.mapNotNull { form ->
        val id = lexicon.preferredCorrectionId(form) ?: return@mapNotNull null
        val original = lexicon.word(id)
        if (!lexicon.predictions.allows(original) || !eligible(original)) return@mapNotNull null
        lexicon.predictions.display(original).takeIf(eligible)
    }

internal fun contextualSuggestionDeadline(startedAt: Long, typedAt: Long?, shortPrefix: Boolean, length: Int): Long {
    if (!shortPrefix) return startedAt + CONTEXTUAL_SUGGESTION_WINDOW_MS
    val requestDeadline = startedAt + SHORT_PREFIX_SUGGESTION_WINDOW_MS
    if (typedAt == null) return requestDeadline
    val keyDeadline = typedAt + SHORT_PREFIX_KEY_WINDOW_MS
    val firstLetterDeadline = maxOf(typedAt + FIRST_LETTER_KEY_WINDOW_MS, startedAt + FIRST_LETTER_WORK_WINDOW_MS)
    return if (length == 1) minOf(requestDeadline, keyDeadline, firstLetterDeadline)
    else minOf(requestDeadline, keyDeadline)
}

internal object ContextualPrefixNative {
    @JvmStatic external fun open(model: ByteArray, tokenizer: ByteArray, libraries: ByteArray,
        catalogue: ByteArray): Long
    @JvmStatic external fun openWordBoundary(model: ByteArray, libraries: ByteArray, catalogue: ByteArray,
        boundaries: ByteArray): Long
    @JvmStatic external fun suggest(handle: Long, history: ByteArray, prefix: ByteArray, placeCases: Int): Array<String>?
    @JvmStatic external fun suggestWithin(handle: Long, history: ByteArray, prefix: ByteArray,
        placeCases: Int, budgetMs: Long): Array<String>?
    @JvmStatic external fun suggestScored(handle: Long, history: ByteArray, prefix: ByteArray,
        placeCases: Int, probabilities: DoubleArray): Array<String>?
    @JvmStatic external fun warmHistory(handle: Long, history: ByteArray): Boolean
    @JvmStatic external fun close(handle: Long)
}

/** The baseline stays available while the contextual scorer loads. */
internal class ContextualPrefixRanker(
    private val context: Context,
    private val main: Handler,
    cancelRequests: () -> Unit,
) : AutoCloseable {
    private val worker = KeyboardWorkers.single("ContextualRussianPrefix", Process.THREAD_PRIORITY_BACKGROUND)
    private val additionalRanker = (context.applicationContext as? EmbeddedRussianRankerHost)?.createRussianRanker()
    private val preparing = AtomicBoolean()
    private val installed = additionalRanker != null || try {
        context.assets.list(ASSET_DIRECTORY)?.contains("model.gguf") == true
    } catch (_: IOException) {
        false
    }
    private val prefs = Appearance.prefs(context)
    private fun predictionsEnabled() = WordSuggestionMode.read(prefs).nextWord

    @Volatile private var enabled = predictionsEnabled()
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (WordSuggestionMode.affectedBy(key)) {
            val allow = predictionsEnabled()
            if (!allow && !closed) cancelRequests()
            setEnabled(allow)
        }
    }

    val available get() = installed && enabled
    val hasAdditionalRanker get() = additionalRanker != null
    val hasCausalSource = additionalRanker != null &&
        context.assets.list(CAUSAL_DIRECTORY)?.contains("model.gguf") == true
    private var handle = 0L // Owned only by worker.
    val hasMnnSource = hasCausalSource &&
        context.assets.list(MNN_DIRECTORY)?.contains("catalogue.tsv") == true
    private var causalHandle: Long? = null
    private var mnnHandle: Long? = null
    private var mnnRequests = 0
    private var mnnCompleted = 0
    private var tried = false
    @Volatile private var closed = false
    @Volatile private var preparedNativeHistory: String? = null

    @Volatile private var visible = true
    private val releaseHiddenModel = Runnable {
        if (!closed && !visible) worker.execute {
            if (!closed && !visible) releaseModel()
        }
    }

    // Visibility changes and close() are serialized on the IME main thread.
    // The native handle is only read and released by its own executor.
    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        // Retire only the previous packaged model, including when prediction is disabled.
        // Never block the IME or start its inference thread for cache maintenance.
        val app = context.applicationContext
        Dispatchers.IO.asExecutor().execute {
            val obsolete = File(app.noBackupFilesDir, "prefix-ranker/open-choice-1")
            if (obsolete.isDirectory) obsolete.deleteRecursively()
        }
    }

    private fun setEnabled(value: Boolean) {
        if (closed || value == enabled) return
        enabled = value
        if (!value) {
            main.removeCallbacks(releaseHiddenModel)
            // Serialized behind any in-flight inference. A later enable can load lazily.
            worker.execute { releaseModel() }
        }
    }

    fun setKeyboardVisible(value: Boolean) {
        if (!installed) return
        visible = value
        main.removeCallbacks(releaseHiddenModel)
        if (!value && enabled && !closed) main.postDelayed(releaseHiddenModel, HIDDEN_MODEL_GRACE_MS)
    }

    private fun releaseModel() {
        lastNativeCompletion = null
        preparedNativeHistory = null
        if (handle != 0L) ContextualPrefixNative.close(handle)
        handle = 0L
        tried = false
    }

    private fun load(): Long {
        if (!enabled || closed) return 0L
        if (tried) return handle
        tried = true
        handle = try {
            val directory = File(context.noBackupFilesDir, ASSET_DIRECTORY)
            val catalogue = unpack(directory, "catalogue-v2.bin")
            val prior = "${catalogue.name}.word-prior-v1"
            if (context.assets.list(ASSET_DIRECTORY)?.contains(prior) == true) {
                try {
                    unpack(directory, prior)
                } catch (_: IOException) {
                    // The native search can still score candidates from the model directly.
                }
            }
            val tokenizer = unpack(directory, "tokenizer.model")
            val model = unpack(directory, "model.gguf")
            // Select the validated sixteen-candidate batched search.
            File(directory, "${catalogue.name}.batched").createNewFile()
            System.loadLibrary("govorun_prefix_lab")
            ContextualPrefixNative.open(
                model.path.encodeToByteArray(),
                tokenizer.path.encodeToByteArray(),
                context.applicationInfo.nativeLibraryDir.encodeToByteArray(),
                catalogue.path.encodeToByteArray(),
            )
        } catch (_: IOException) {
            0L
        } catch (_: UnsatisfiedLinkError) {
            0L
        }
        return handle
    }

    private fun loadCausalSource(useMnn: Boolean): Long {
        val known = if (useMnn) mnnHandle else causalHandle
        known?.let { return it }
        val assets = if (useMnn) MNN_DIRECTORY else CAUSAL_DIRECTORY
        val opened = try {
            val directory = File(context.noBackupFilesDir, assets)
            val model = unpack(directory, "model.gguf", assets)
            val catalogue = unpack(directory, "catalogue.tsv", assets)
            val boundaries = unpack(directory, "boundaries.txt", assets)
            ContextualPrefixNative.openWordBoundary(
                model.path.encodeToByteArray(),
                context.applicationInfo.nativeLibraryDir.encodeToByteArray(),
                catalogue.path.encodeToByteArray(),
                boundaries.path.encodeToByteArray(),
            )
        } catch (_: IOException) {
            0L
        } catch (_: UnsatisfiedLinkError) {
            0L
        }
        if (useMnn) mnnHandle = opened else causalHandle = opened
        return opened
    }

    private fun unpack(directory: File, name: String, assetDirectory: String = ASSET_DIRECTORY): File {
        val target = File(directory, name)
        if (target.isFile) return target
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Prefix model directory unavailable")
        val partial = File.createTempFile(name, ".incoming", directory)
        try {
            context.assets.open("$assetDirectory/$name").use { asset ->
                partial.outputStream().use { asset.copyTo(it) }
            }
            if (!partial.renameTo(target)) throw IOException("Could not install prefix model asset")
            return target
        } finally {
            partial.delete()
        }
    }

    fun prepare(restoredHistory: () -> String? = { null }) {
        val ranker = additionalRanker ?: return
        if (!enabled || closed || !preparing.compareAndSet(false, true)) return
        try {
            worker.execute {
                if (closed) return@execute
                // Both models must be ready before the restored row invites the next keystroke.
                val masked = CompletableFuture.runAsync({
                    if (!closed) {
                        ranker.prepare()
                        if (!closed && !hasCausalSource) restoredHistory()?.let(ranker::prepareHistory)
                    }
                }, maskedLoader)
                val previousPriority = Process.getThreadPriority(Process.myTid())
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
                try {
                    load()
                } finally {
                    try {
                        masked.join()
                    } catch (error: CompletionException) {
                        Log.w("RussianWordProposalRanker", "Masked model preparation failed", error.cause)
                    } finally {
                        Process.setThreadPriority(previousPriority)
                    }
                }
                if (!closed && hasMnnSource) {
                    val started = SystemClock.elapsedRealtime()
                    if (loadCausalSource(useMnn = true) == 0L) {
                        mnnHandle = null
                    } else {
                        Log.i("RussianWordProposalRanker", "preloadMs=${SystemClock.elapsedRealtime() - started}")
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // The input method closed during preparation.
        }
    }

    fun prepareHistory(history: String, current: () -> Boolean) {
        val ranker = additionalRanker ?: return
        if (!enabled || closed || history.isBlank() || !current()) return
        prepare()
        try {
            worker.execute {
                if (!closed && current()) ranker.prepareHistory(history)
            }
        } catch (_: RejectedExecutionException) {
            // The input method closed as history was being queued.
        }
    }

    data class Ranking(
        val words: List<String>,
        val usesCausalSource: Boolean = false,
        val nativeWords: List<String> = emptyList(),
    )

    private data class NativeCompletion(val history: String, val prefix: String, val placeCases: Int, val words: List<String>)
    @Volatile private var lastNativeCompletion: NativeCompletion? = null

    fun cachedMaskedCompletion(history: String, prefix: String, native: List<String> = emptyList()): List<String> =
        if (closed || hasCausalSource) native
        else additionalRanker?.rankCachedPrefix(history, prefix, native) ?: native

    fun cachedCompletion(history: String, prefix: String, placeCases: Int): List<String> {
        if (!enabled) return emptyList()
        val cached = lastNativeCompletion ?: return emptyList()
        if (cached.history != history || cached.placeCases != placeCases ||
            prefix.length <= cached.prefix.length || !prefix.startsWith(cached.prefix)) return emptyList()
        return cached.words.filter { word ->
            word.length > prefix.length && TypedLexicon.key(word).startsWith(prefix)
        }
    }

    fun shouldReuseSecondLetter(prefix: String, deadline: Long): Boolean =
        prefix.length == 2 && !hasCausalSource &&
            deadline - SystemClock.uptimeMillis() <= SECOND_LETTER_CONTEXT_REUSE_WINDOW_MS

    fun preparedFallback(
        history: String,
        prefix: String,
        cached: List<String>,
        ahead: Pair<CompletableFuture<Ranking>, CompletableFuture<Ranking>>?,
        reuseSecondLetter: Boolean,
        useFirstLetterCache: Boolean,
    ): Ranking {
        if (reuseSecondLetter) {
            val ready = ahead?.second?.getNow(null)?.takeIf { it.words.isNotEmpty() } ?: ahead?.first?.getNow(null)
            val words = ready?.words?.takeIf { it.isNotEmpty() } ?: cachedMaskedCompletion(history, prefix, cached)
            return Ranking(words, nativeWords = ready?.nativeWords ?: cached)
        }
        val words = if (useFirstLetterCache && prefix.length == 1) cachedMaskedCompletion(history, prefix) else cached
        return Ranking(words)
    }

    fun offerAhead(history: String, prefix: String, placeCases: Int, deadline: Long, current: () -> Boolean):
        Pair<CompletableFuture<Ranking>, CompletableFuture<Ranking>> {
        val partial = CompletableFuture<Ranking>()
        val complete = CompletableFuture<Ranking>()
        offer(history, prefix, placeCases, emptyList(), 0, deadline,
            current = { current() && !complete.isCancelled },
            fallbackReady = { partial.complete(it) },
            ranked = { complete.complete(it) })
        return partial to complete
    }

    fun offer(history: String, prefix: String, placeCases: Int, attested: List<String>, attestedContextWords: Int,
        deadline: Long? = null, prepareRestoredHistory: Boolean = false, current: () -> Boolean,
        fallbackReady: (Ranking) -> Unit, ranked: (Ranking) -> Unit) {
        if (!enabled || closed || history.isBlank()) return
        prepare()
        try {
            worker.execute {
                if (!enabled || closed || !current()) return@execute
                if (preparedNativeHistory != history) preparedNativeHistory = null
                val order = suggest(
                    history, prefix, placeCases, attested, attestedContextWords, deadline, prepareRestoredHistory, fallbackReady
                ) { !closed && current() }
                if (closed || !current()) return@execute
                ranked(order)
                if (prefix.isEmpty() && !hasCausalSource && current() && preparedNativeHistory == null) {
                    val model = load()
                    if (model != 0L && !closed && current() &&
                        ContextualPrefixNative.warmHistory(model, history.encodeToByteArray())) {
                        preparedNativeHistory = history
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // The input method closed as an asynchronous suggestion was being delivered.
        }
    }

    private fun suggest(history: String, prefix: String, placeCases: Int, attested: List<String>,
        attestedContextWords: Int, deadline: Long?, prepareRestoredHistory: Boolean, fallbackReady: (Ranking) -> Unit,
        current: () -> Boolean): Ranking {
        val ranker = additionalRanker
        if (!hasCausalSource && prefix.isEmpty() && ranker != null) {
            val masked = ranker.rank(history, prefix, emptyList(), emptyList(), attested, attestedContextWords,
                false, baselineReady = {}, current = current)
            if (!masked.isNullOrEmpty()) return Ranking(masked)
            if (!current()) return Ranking(emptyList())
        }
        val model = load()
        if (model == 0L || !current()) return Ranking(emptyList())
        val bytes = history.encodeToByteArray()
        val key = prefix.encodeToByteArray()
        if (!hasCausalSource) {
            if (prepareRestoredHistory && prefix.length in 1..3) {
                // A restored partial word has no preceding Space event to prepare the context.
                ranker?.prepareHistory(history)
                if (!current()) return Ranking(emptyList())
            }
            val nativeWords = if (prefix.length == 1 && deadline != null) {
                // Leave time to rerank and merge the candidates before publication.
                val budget = deadline - SystemClock.uptimeMillis() - 6L
                ContextualPrefixNative.suggestWithin(model, bytes, key, placeCases, budget)
            } else {
                ContextualPrefixNative.suggest(model, bytes, key, placeCases)
            }
            val words = nativeWords?.asList().orEmpty()
            if (!closed && prefix.length in 1..3 && words.isNotEmpty()) {
                lastNativeCompletion = NativeCompletion(history, prefix, placeCases, words)
            }
            val native = Ranking(words, nativeWords = words)
            if (prefix.isEmpty() || ranker == null || !current()) return native
            // A narrow prefix favors the lexical model's full forms over masked token scores.
            if (prefix.length > 3 && words.isNotEmpty()) return native
            fallbackReady(native)
            return native.copy(words = ranker.rankCachedPrefix(history, prefix, words) ?: words)
        }
        checkNotNull(ranker)
        val probabilities = DoubleArray(16)
        val words = ContextualPrefixNative.suggestScored(model, bytes, key, placeCases, probabilities).orEmpty()
        if (!current()) return Ranking(emptyList())
        var fallback = Ranking(words.asList())
        fallbackReady(fallback)
        val native = words.mapIndexed { index, word -> RussianRankedWord(word, probabilities[index]) }
        fun fromCausalSource(useMnn: Boolean): List<RussianRankedWord> {
            if (!current()) return emptyList()
            val source = loadCausalSource(useMnn)
            if (source == 0L || !current()) return emptyList()
            val probabilities = DoubleArray(24)
            val normalized = Normalizer.normalize(history, Normalizer.Form.NFKC).encodeToByteArray()
            return ContextualPrefixNative.suggestScored(source, normalized, key, placeCases, probabilities)
                .orEmpty().mapIndexed { index, word -> RussianRankedWord(word, probabilities[index]) }
        }
        val wantsMnn = prefix.isEmpty() && hasMnnSource
        val proposed = if (wantsMnn) {
            mnnRequests++
            fromCausalSource(useMnn = true)
        } else emptyList()
        val causal = proposed.ifEmpty {
            if (hasCausalSource) fromCausalSource(useMnn = false) else emptyList()
        }
        val hasCausal = causal.isNotEmpty()
        val refined = ranker.rank(history, prefix, native, causal, attested,
            attestedContextWords, proposed.isNotEmpty(), baselineReady = { baseline ->
                if (current()) {
                    fallback = Ranking(baseline, usesCausalSource = hasCausal)
                    fallbackReady(fallback)
                }
            }, current = current) ?: return fallback
        if (wantsMnn && proposed.isNotEmpty() && current()) {
            mnnCompleted++
            if (mnnCompleted == 1 || mnnRequests % 32 == 0) {
                Log.i("RussianWordProposalRanker", "completed=$mnnCompleted/$mnnRequests")
            }
        }
        return Ranking(refined, usesCausalSource = hasCausal)
    }

    override fun close() {
        if (closed) return
        closed = true
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        main.removeCallbacks(releaseHiddenModel)
        preparedNativeHistory = null
        lastNativeCompletion = null
        worker.execute {
            additionalRanker?.close()
            causalHandle?.takeIf { it != 0L }?.let(ContextualPrefixNative::close)
            mnnHandle?.takeIf { it != 0L }?.let(ContextualPrefixNative::close)
            releaseModel()
        }
        worker.shutdown()
    }

    companion object {
        private val maskedLoader by lazy { KeyboardWorkers.single("KeyboardMaskedPreparation", Process.THREAD_PRIORITY_DEFAULT) }
        private const val ASSET_DIRECTORY = "prefix-ranker/govorun-ru-s2-q8"
        private const val CAUSAL_DIRECTORY = "prefix-ranker/causal-word-2"
        private const val MNN_DIRECTORY = "prefix-ranker/next-word-list-1"
    }
}

internal fun String.isRussianPredictionPrefix() =
    length <= 24 && TypedLexicon.key(this).all { it in 'а'..'я' }
