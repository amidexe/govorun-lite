package com.govorun.lite.transcriber

import android.content.Context
import android.util.Log
import com.govorun.lite.shared.SharedDictionary
import com.govorun.lite.util.DictionaryRegexPrefs
import com.govorun.lite.util.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Native preference port. All replacement rules execute in the shared core. */
object Dictionary {
    suspend fun applyReplacements(context: Context, text: String): String = try {
        val enabled = Prefs.isDictionaryEnabled(context)
        val raw = Prefs.getDictionary(context)
        withContext(Dispatchers.Default) {
            val regexEnabled = enabled && DictionaryRegexPrefs.read(context)
            if (enabled && raw.isNotBlank() && text.isNotBlank() && Prefs.dictationPhonetics(context)) {
                SharedDictionary.applySpoken(context.assets, raw, text, regexEnabled)
            } else SharedDictionary.apply(text, raw, enabled, regexEnabled)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Log.w("Dictionary", "Shared dictionary unavailable; preserving recognized text")
        text
    }

    internal fun applyRules(text: String, raw: String): String = SharedDictionary.apply(text, raw, true)
}
