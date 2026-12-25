package ru.govorun.keyboard

import android.icu.text.BreakIterator
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import ru.govorun.keyboard.ui.LITERAL_KEY
import java.time.LocalDate
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToLong

/** Numeric facts only. The application persists batches away from the input thread. */
interface KeyboardStatisticsHost {
    fun countableField(info: EditorInfo?): Boolean
    fun recordInputDay(day: String, words: Long, swipeWords: Long, characters: Long, swipeMillimetres: Long, voiceWords: Long, startedAt: Long)
}

internal class KeyboardInputMeter(private val host: KeyboardStatisticsHost?) {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { flush() }
    private val characters = BreakIterator.getCharacterInstance(Locale.ROOT)
    private var enabled = false
    private var pendingLetters = 0
    private var day = ""
    private var nextDayAt = 0L
    private var firstEvent = 0L
    private var wordStarted = 0L
    private var words = 0L
    private var swipes = 0L
    private var chars = 0L
    private var millimetres = 0L
    private var voice = 0L

    fun start(info: EditorInfo?, sameField: Boolean) {
        val active = host?.countableField(info) == true
        if (!sameField || enabled != active) finish()
        enabled = active && host != null
        nextDayAt = 0L
    }

    fun key(value: String, enterIsAction: Boolean, undo: Boolean) {
        if (!ready()) return
        when (value) {
            "⌫" -> if (!undo && pendingLetters > 0) pendingLetters--
            "Пробел" -> { boundary(); chars++ }
            "↵" -> { boundary(); if (!enterIsAction) chars++ }
            else -> {
                val text = value.removePrefix(LITERAL_KEY)
                chars += graphemes(text)
                text.codePoints().forEach { ch ->
                    if (Character.isLetterOrDigit(ch)) {
                        if (pendingLetters == 0) wordStarted = android.os.SystemClock.elapsedRealtime()
                        pendingLetters++
                    }
                    else if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) boundary()
                }
            }
        }
    }

    fun swipeWord(text: String) {
        if (!ready()) return
        boundary(); words++; swipes++; chars += graphemes(text)
    }

    fun suggestion(previous: String, chosen: String, replacingSwipe: Boolean, next: Boolean) {
        if (!ready() || replacingSwipe) return
        if (next || pendingLetters > 0 || previous.isEmpty()) {
            pendingLetters = 0
            words++
            chars += if (next || previous.isEmpty()) graphemes(chosen) else
                if (chosen.startsWith(previous, ignoreCase = true)) graphemes(chosen.substring(previous.length)) else 0
        }
    }

    fun dictation(text: String) {
        if (!ready()) return
        boundary()
        var inWord = false
        text.codePoints().forEach { ch ->
            if (Character.isLetterOrDigit(ch)) {
                if (!inWord) voice++
                inWord = true
            } else if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                inWord = false
            }
        }
    }

    fun trace(points: List<TracePoint>, width: Int, height: Float, xdpi: Float, ydpi: Float) {
        if (!ready() || width <= 0 || height <= 0 || xdpi !in 50f..1500f || ydpi !in 50f..1500f) return
        var length = 0.0
        for (i in 1 until points.size) length += hypot((points[i].x - points[i - 1].x) * width / xdpi,
            (points[i].y - points[i - 1].y) * height / ydpi)
        if (length.isFinite()) millimetres += (length * 25.4).roundToLong()
    }

    fun boundary() {
        if (pendingLetters == 0) return
        words++
        if (firstEvent == 0L || wordStarted < firstEvent) firstEvent = wordStarted
        pendingLetters = 0
    }
    fun finish() { boundary(); flush(); enabled = false }
    private fun ready(): Boolean {
        if (!enabled) return false
        if (System.currentTimeMillis() >= nextDayAt) {
            val zone = java.time.ZoneId.systemDefault()
            val now = LocalDate.now(zone)
            if (day != now.toString()) { boundary(); flush(); day = now.toString() }
            nextDayAt = now.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        if (firstEvent == 0L) {
            firstEvent = android.os.SystemClock.elapsedRealtime()
            handler.postDelayed(timeout, 2500)
        }
        return true
    }
    private fun flush() {
        handler.removeCallbacks(timeout)
        if (day.isNotEmpty() && words + swipes + chars + millimetres + voice > 0)
            host?.recordInputDay(day, words, swipes, chars, millimetres, voice, firstEvent)
        firstEvent = 0; words = 0; swipes = 0; chars = 0; millimetres = 0; voice = 0
    }
    private fun graphemes(text: String): Int {
        if (text.length <= 1) return text.length
        characters.setText(text); characters.first()
        var count = 0
        while (characters.next() != BreakIterator.DONE) count++
        return count
    }
}
