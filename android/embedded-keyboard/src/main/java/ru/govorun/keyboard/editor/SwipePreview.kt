// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import android.os.SystemClock
import android.view.View
import ru.govorun.keyboard.*
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.keyboard.ui.updateVoiceControls
import kotlin.math.abs

/** A tentative label only. The original, complete stroke always decides the insertion. */
internal class SwipePreview(private val ime: KeyboardService, private val keys: KeyboardSurface) {
    private var x = Float.NaN
    private var y = Float.NaN
    private var releasedAt: Long? = null
    @Volatile private var generation = 0L
    private var nextSample = 0L
    private var lastMove = 0L
    private var running = false
    private var scheduled = false
    private val sample = Runnable {
        scheduled = false
        val now = SystemClock.uptimeMillis()
        val settled = now - lastMove >= SETTLE_MS
        if (!settled && now < nextSample) schedule() else preview(settled)
    }

    fun move(px: Float, py: Float) {
        if (abs(px - x) <= keys.touchSlop && abs(py - y) <= keys.touchSlop) return
        x = px
        y = py
        lastMove = SystemClock.uptimeMillis()
        if (nextSample == 0L) nextSample = lastMove + INTERVAL_MS
        schedule()
    }

    // One wake-up and at most one inference in flight. New motion replaces the snapshot.
    private fun schedule() {
        if (running || scheduled) return
        scheduled = true
        keys.handler.postAtTime(sample, minOf(nextSample, lastMove + SETTLE_MS))
    }

    private fun available(): Boolean = with(ime) {
        visible && !password && surface === keys && keys.swiping && keys.acceptsWordSwipes &&
            !voice.active && !header.recovering &&
            (header.candidateStrip.visibility != View.GONE ||
                header.commandBar.visibility == View.VISIBLE && !header.commandBar.manuallyOpen) &&
            decodingSwipeRevision == null && !decodeWorker.isShutdown &&
            (!privateMode || isKeyboardLookup(currentInputEditorInfo) ||
                KeyboardTextContext.allowsDictionarySuggestions(currentInputEditorInfo?.inputType ?: 0)) &&
            KeyboardPreferences.suggestsWhileTyping(Appearance.prefs(ime))
    }

    private fun preview(settled: Boolean) = with(ime) {
        if (!available() || keys.trace.size < 3) return
        val ticket = generation
        val rev = revision
        val shown = header.swipeHint.text.toString().lowercase(java.util.Locale.ROOT)
        val language = keys.keyboardLayout.tag
        val points = keys.trace.swipeSnapshot(released = false)
        val bounds = keys.letterBounds()
        val filter = Appearance.prefs(ime).getBoolean(KeyboardPreferences.PROFANITY, true)
        nextSample = SystemClock.uptimeMillis() + INTERVAL_MS
        running = true
        val motion = lastMove
        decodeWorker.execute {
            if (ticket != generation) return@execute
            val word = withSwipeDecoder {
                if (!swipeSession.isPrepared(language)) null
                else if (settled) swipeSession.engine(language).decode(points, bounds, personalize = false)
                    .firstOrNull { suggestionFilter.visible(it, filter) }
                else swipeSession.partialSpelling(language, points, bounds, shown)
                    ?.takeIf { it.length >= 2 && suggestionFilter.visible(it, filter) }
            }
            main.post {
                if (ticket != generation) return@post
                running = false
                if (rev != revision || !available() || keys.keyboardLayout.tag != language) return@post
                if (!settled || motion != lastMove) schedule()
                if (settled && motion != lastMove) return@post
                if (word == null) return@post
                show(when {
                    capsLock -> word.uppercase(java.util.Locale.ROOT)
                    keys.upper -> word.replaceFirstChar(Char::uppercase)
                    else -> word
                })
            }
        }
    }

    fun stop(released: Boolean = false) {
        generation++
        nextSample = 0L
        running = false
        scheduled = false
        keys.handler.removeCallbacks(sample)
        x = Float.NaN
        y = Float.NaN
        releasedAt = if (released) ime.decodingSwipeRevision else null
        if (releasedAt == null) show("")
    }

    fun finished(revision: Long) {
        if (releasedAt == revision) {
            releasedAt = null
            show("")
        }
    }

    private fun show(word: String) {
        if (ime.surface !== keys) return
        val header = ime.header
        if (header.swipeHint.text.toString() == word) return
        if (word.isNotEmpty()) header.swipeHint.setTextColor((ime.renderedPalette ?: Appearance.palette(ime)).text)
        val toggled = header.swipeHint.text.isEmpty() != word.isEmpty()
        header.swipeHint.text = word
        if (toggled) header.updateVoiceControls()
    }

    private companion object {
        const val INTERVAL_MS = 64L
        const val SETTLE_MS = 52L
    }
}
