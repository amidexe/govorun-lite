package com.govorun.lite.transcriber

import android.content.Context
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.shared.SharedDictionary
import com.govorun.lite.util.Prefs
import ru.govorun.keyboard.DictationTermResult
import ru.govorun.keyboard.editor.normalizeSelectedDictationTerm
import org.json.JSONObject

/** Value-only JNI adapters for the common dictionary editor. */
internal object DictionaryRuleEditor {
    fun addTerm(raw: String, input: String): String {
        val result = SharedDictionary.evaluate(JSONObject().put("kind", "addEntry")
            .put("raw", raw).put("input", input).put("termSection", "Термины"))
        require(!result.has("reason")) { result.getString("reason") }
        return result.getString("raw")
    }

    fun saveIfCurrent(context: Context, expected: String, updated: String): Boolean =
        GovorunAccountRepository.withSyncedContentMutation(context) {
            if (Prefs.getDictionary(context) != expected) return@withSyncedContentMutation false
            if (updated != expected) store(context, expected, updated)
            true
        }

    fun addSelectedTerm(context: Context, selected: String): DictationTermResult {
        val term = normalizeSelectedDictationTerm(selected) ?: return DictationTermResult.INVALID
        return try {
            GovorunAccountRepository.withSyncedContentMutation(context) {
                val current = Prefs.getDictionary(context)
                val updated = addTerm(current, term)
                if (updated == current) DictationTermResult.ALREADY_PRESENT
                else {
                    store(context, current, updated)
                    DictationTermResult.ADDED
                }
            }
        } catch (_: IllegalArgumentException) {
            DictationTermResult.INVALID
        } catch (_: Exception) {
            DictationTermResult.FAILED
        }
    }

    private fun store(context: Context, before: String, value: String) {
        SharedDictionary.validate(before, value)
        GovorunAccountRepository.recordSyncedContentChange(context)
        Prefs.setDictionary(context, value)
    }

    fun upsertTextMapping(raw: String, recognized: String, replacement: String): String =
        SharedDictionary.evaluate(JSONObject().put("kind", "textMapping").put("raw", raw)
            .put("recognized", recognized).put("replacement", replacement)).getString("raw")
}
