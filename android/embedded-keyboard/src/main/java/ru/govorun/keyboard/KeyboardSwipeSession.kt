// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import ru.govorun.keyboard.suggestions.TypingCompletionData
import ru.govorun.swipecore.GestureInput
import ru.govorun.swipecore.SwipeEncoder

/** Owned by the keyboard's decode worker; destroyed after its last queued gesture. */
internal class KeyboardSwipeSession(private val context: Context) {
    private var encoder: SwipeEncoder? = null
    private val engines = mutableMapOf<String, KeyboardSwipeEngine>()

    fun engine(language: String) = engines.getOrPut(language) {
        val shared = encoder ?: SwipeEncoder().also { encoder = it }
        KeyboardSwipeEngine(context, language, shared)
    }

    fun prepare(language: String) {
        if (isPrepared(language)) return
        val measure = android.util.Log.isLoggable("GovorunSwipeTiming", android.util.Log.DEBUG)
        val start = if (measure) android.os.SystemClock.uptimeMillis() else 0
        val engine = engine(language)
        val initialized = if (measure) android.os.SystemClock.uptimeMillis() else 0
        engine.warmup()
        val warmed = if (measure) android.os.SystemClock.uptimeMillis() else 0
        if (language == "ru") {
            TypingCompletionData.get(context.assets, language)
            val typed = if (measure) android.os.SystemClock.uptimeMillis() else 0
            PersonalDictionary.profile(context).properNames.prepare()
            if (measure) android.util.Log.d("GovorunSwipeTiming",
                "prepare start=$start init=${initialized - start} warm=${warmed - initialized} " +
                    "typed=${typed - warmed} names=${android.os.SystemClock.uptimeMillis() - typed}")
        }
    }

    fun isPrepared(language: String) = language in engines

    fun partialSpelling(language: String, points: List<TracePoint>, bounds: Map<Char, FloatArray>,
        shown: String): String? {
        val model = encoder ?: return null
        val russian = language == "ru"
        val alphabet = if (russian) GestureInput.ALPHABET else GestureInput.ENGLISH_ALPHABET
        val boxes = DoubleArray(alphabet.length * 4)
        for ((i, letter) in alphabet.withIndex()) {
            val rect = bounds[letter] ?: return null
            for (j in 0..3) boxes[i * 4 + j] = rect[j].toDouble()
        }
        val x = DoubleArray(points.size) { points[it].x }
        val y = DoubleArray(points.size) { points[it].y }
        val time = DoubleArray(points.size) { points[it].time }
        val input = if (russian) GestureInput.prepare(x, y, time, boxes)
            else GestureInput.prepareEnglish(x, y, time, boxes)
        val engine = engines[language] ?: return null
        // While moving, prefer an extension. Never replace a label just to show
        // another guess of the same length. At rest the full decoder takes over.
        return model.partialSpelling(input, alphabet) {
            it.length > shown.length && (shown.isEmpty() || it.startsWith(shown.dropLast(1))) &&
                engine.hasPrefix(it)
        }
    }

    fun release() {
        try {
            for (engine in engines.values) withSwipeDecoder { engine.close() }
        } finally {
            engines.clear()
            val loaded = encoder
            encoder = null
            loaded?.let { withSwipeDecoder { it.close() } }
        }
    }
}
