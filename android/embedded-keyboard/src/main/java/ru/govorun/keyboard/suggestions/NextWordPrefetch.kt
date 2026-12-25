// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.os.Handler
import java.util.concurrent.atomic.AtomicLong
import ru.govorun.keyboard.KeyboardTextContext

private const val NEXT_WORD_PREFETCH_DELAY_MS = 24L

/** Share the same pending history between the idle callback and the space key. */
internal class NextWordPrefetch(
    private val main: Handler,
    private val contextualPrefixRanker: ContextualPrefixRanker,
    private val generation: AtomicLong,
) {
    private data class NextWordPreview(val history: String, val generation: Long)
    @Volatile private var nextWordPreview: NextWordPreview? = null

    fun onSpaceDown() {
        val preview = nextWordPreview ?: return
        contextualPrefixRanker.prepareHistory(preview.history) { generation.get() == preview.generation }
    }

    fun cancel() {
        nextWordPreview = null
    }

    fun schedule(nextWordText: String, type: Int, length: Int, request: Long, startedAt: Long, current: () -> Boolean) {
        val next = KeyboardTextContext.analyze(nextWordText, "", type, reachesStart = false).contextualPrefixHistory
        nextWordPreview = NextWordPreview(next, request)
        if (length >= 3) {
            // A long prefix can be a finished word. A short one only prefetches on Space down.
            main.postAtTime({
                if (current()) contextualPrefixRanker.prepareHistory(next, current)
            }, startedAt + NEXT_WORD_PREFETCH_DELAY_MS)
        }
    }
}
