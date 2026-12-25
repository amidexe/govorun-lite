// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import com.product.ui.ProductTokens
import java.util.concurrent.Executors
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardLayout
import ru.govorun.keyboard.decodeTextSwipe
import ru.govorun.keyboard.visibleSwipeWords
import ru.govorun.keyboard.suggestions.KeyboardProfanityFilter
import ru.govorun.keyboard.suggestions.PracticeSwipeScoring
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.TracePoint
import ru.govorun.keyboard.KeyboardSwipeEngine
import ru.govorun.keyboard.withSwipeDecoder

@Composable
internal fun SwipeLessonPractice() {
    val context = LocalContext.current.applicationContext
    var result by remember { mutableStateOf("Проведите по буквам") }
    val decoder = remember(context) { PracticeDecoder(context) }
    DisposableEffect(decoder) { onDispose { decoder.close() } }
    Column {
        Text(result, Modifier.padding(ProductTokens.Spacing.Screen).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleLarge)
        PracticeSurface { trace, bounds ->
            decoder.read(trace, bounds) { words ->
                result = words.firstOrNull() ?: "Попробуйте провести по буквам ещё раз"
            }
        }
    }
}

@Composable
internal fun PracticeSurface(
    modifier: Modifier = Modifier,
    onContact: (Boolean) -> Unit = {},
    mute: Boolean = false,
    onSwipe: (List<TracePoint>, Map<Char, FloatArray>) -> Unit,
) {
    val submit by rememberUpdatedState(onSwipe)
    val contact by rememberUpdatedState(onContact)
    AndroidView(modifier = modifier.fillMaxWidth(), factory = { viewContext ->
        lateinit var keys: KeyboardSurface
        keys = KeyboardSurface(viewContext, action = {}, cursor = {}, startDeleteRepeat = { null },
            swipe = { trace -> submit(trace, keys.letterBounds()) })
        keys.keyboardLayout = KeyboardLayout.RUSSIAN
        keys.practiceWordSwipes = true
        if (mute) {
            keys.pressSounds.silence()
            keys.isSoundEffectsEnabled = false
        }
        var letter = false
        keys.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    letter = keys.keys.any { it.value.singleOrNull()?.isLetter() == true && it.rect.contains(event.x, event.y) }
                    contact(letter)
                    if (letter) view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    contact(false)
                    view.parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            !letter
        }
        keys
    })
}

/** Uses the IME's decoder, without an editor, word learning or a write to the user's gesture settings. */
internal class PracticeDecoder(
    private val context: Context,
    private val layout: KeyboardLayout = KeyboardLayout.RUSSIAN,
) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var engine: KeyboardSwipeEngine? = null
    private val scoring = PracticeSwipeScoring(context.applicationContext)
    private val filter by lazy(LazyThreadSafetyMode.NONE) { KeyboardProfanityFilter(context.assets) }
    private var revision = 0

    fun read(points: List<TracePoint>, bounds: Map<Char, FloatArray>,
        history: List<String> = emptyList(), show: (List<String>) -> Unit) {
        val current = ++revision
        worker.execute {
            val word = withSwipeDecoder {
                val decoder = engine ?: KeyboardSwipeEngine(context, layout.tag).also { engine = it }
                val enabled = Appearance.prefs(context).getBoolean(KeyboardPreferences.PROFANITY, true)
                val allowed: (String) -> Boolean = { !enabled || filter.visible(it, true) }
                decoder.decodeTextSwipe(points, bounds, personalize = false, history = history,
                    explicitWords = emptyList(), scoring = { scoring },
                    permitted = allowed).visibleSwipeWords(permitted = allowed)
            }
            main.post { if (revision == current) show(word.orEmpty()) }
        }
    }

    fun releaseContext() {
        worker.execute {
            scoring.close()
            engine?.close()
            engine = null
        }
    }

    override fun close() {
        revision++
        worker.execute {
            scoring.close()
            engine?.close()
        }
        worker.shutdown()
    }
}
