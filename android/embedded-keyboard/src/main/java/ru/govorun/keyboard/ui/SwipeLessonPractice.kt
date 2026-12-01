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
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyboardSwipeEngine
import ru.govorun.keyboard.TracePoint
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
        AndroidView(modifier = Modifier.fillMaxWidth(), factory = { viewContext ->
            lateinit var keys: KeyboardSurface
            keys = KeyboardSurface(viewContext, action = {}, cursor = {}, startDeleteRepeat = { null },
                swipe = { trace ->
                    decoder.read(trace, keys.letterBounds()) { word ->
                        result = word ?: "Попробуйте провести по буквам ещё раз"
                    }
                })
            keys.russian = true
            keys.practiceWordSwipes = true
            var letter = false
            keys.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        letter = keys.keys.any { it.value.singleOrNull()?.isLetter() == true && it.rect.contains(event.x, event.y) }
                        if (letter) view.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.parent.requestDisallowInterceptTouchEvent(false)
                }
                !letter
            }
            keys
        })
    }
}

/** Uses the IME's decoder, without an editor, word learning or a write to the user's gesture settings. */
private class PracticeDecoder(private val context: Context) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var engine: KeyboardSwipeEngine? = null
    private var revision = 0

    fun read(points: List<TracePoint>, bounds: Map<Char, FloatArray>, show: (String?) -> Unit) {
        val current = ++revision
        worker.execute {
            val word = withSwipeDecoder {
                val decoder = engine ?: KeyboardSwipeEngine(context, "ru").also { engine = it }
                decoder.decode(points, bounds, personalize = false).firstOrNull()
            }
            main.post { if (revision == current) show(word) }
        }
    }

    override fun close() {
        revision++
        worker.execute { engine?.close() }
        worker.shutdown()
    }
}
