// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.Context
import java.io.File
import java.io.IOException
import ru.govorun.keyboard.Appearance
import ru.govorun.swipecore.SwipeContextScorer
import ru.govorun.swipecore.SwipeReview
import ru.govorun.keyboard.ui.WordSuggestionMode
import ru.govorun.keyboard.suggestions.PrefixFiles.ASSET_DIRECTORY
import ru.govorun.keyboard.suggestions.PrefixFiles.unpack

/** Same local language model and serialization in the IME and the exercise.
 * Each host owns the lifetime and scheduling of its native handle. */
internal abstract class SwipeScoring {
    protected abstract fun <T> forSwipe(history: List<String>, fallback: T, query: (Long, ByteArray) -> T): T

    protected fun prefix(history: List<String>) =
        history.takeLast(3).joinToString(" ").lowercase().encodeToByteArray()

    fun swipeMargin(history: List<String>, first: String, second: String) =
        forSwipe(history, Double.NaN) { model, prefix ->
            ContextualPrefixNative.swipeMargin(model, prefix, first.encodeToByteArray(), second.encodeToByteArray())
        }

    fun scorer(history: List<String>) = SwipeContextScorer { request ->
        // Both stages use the same worker slot, prepared prefix and deadline.
        forSwipe<SwipeReview.Response?>(history, null) { model, prefix ->
            val starts = ContextualPrefixNative.swipeStarts(
                model, prefix, request.words.joinToString("\t").encodeToByteArray())
            request.rank(starts) { words ->
                ContextualPrefixNative.swipeScores(model, prefix, words.joinToString("\t").encodeToByteArray())
            }
        }
    }
}

/** Only touched by the single exercise decoder thread. No access to editor text
 * or to learned spellings. Open on the first actual request, never for taps. */
internal class PracticeSwipeScoring(private val context: Context) : SwipeScoring(), AutoCloseable {
    private var handle: Long? = null

    override fun <T> forSwipe(history: List<String>, fallback: T, query: (Long, ByteArray) -> T): T {
        if (history.isEmpty() || !WordSuggestionMode.read(Appearance.prefs(context)).nextWord) return fallback
        return try {
            val model = handle ?: open().also { handle = it }
            if (model == 0L) fallback else query(model, prefix(history))
        } catch (_: UnsatisfiedLinkError) {
            fallback
        }
    }

    private fun open(): Long = try {
        val directory = File(context.noBackupFilesDir, ASSET_DIRECTORY)
        val tokenizer = context.unpack(directory, "tokenizer.model")
        val model = context.unpack(directory, "model.gguf")
        System.loadLibrary("govorun_prefix_lab")
        ContextualPrefixNative.openSwipe(model.path.encodeToByteArray(), tokenizer.path.encodeToByteArray(),
            context.applicationInfo.nativeLibraryDir.encodeToByteArray())
    } catch (_: IOException) {
        0L
    }

    override fun close() {
        handle?.takeIf { it != 0L }?.let(ContextualPrefixNative::close)
        handle = null
    }
}

internal object PrefixFiles {
    const val ASSET_DIRECTORY = "prefix-ranker/govorun-ru-s2-q8"

    fun Context.unpack(directory: File, name: String, assetDirectory: String = ASSET_DIRECTORY): File {
        val target = File(directory, name)
        if (target.isFile) return target
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Prefix model directory unavailable")
        val partial = File.createTempFile(name, ".incoming", directory)
        try {
            assets.open("$assetDirectory/$name").use { asset ->
                partial.outputStream().use { asset.copyTo(it) }
            }
            if (!partial.renameTo(target)) throw IOException("Could not install prefix model asset")
            return target
        } finally {
            partial.delete()
        }
    }
}
