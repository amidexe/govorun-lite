package com.govorun.lite.transcriber

import com.govorun.lite.shared.SharedDictionary
import org.json.JSONObject

/** Value-only JNI adapters for the common dictionary editor. */
internal object DictionaryRuleEditor {
    fun addTerm(raw: String, input: String): String {
        val result = SharedDictionary.evaluate(JSONObject().put("kind", "addEntry")
            .put("raw", raw).put("input", input).put("termSection", "Термины"))
        require(!result.has("reason")) { result.getString("reason") }
        return result.getString("raw")
    }

    fun upsertTextMapping(raw: String, recognized: String, replacement: String): String =
        SharedDictionary.evaluate(JSONObject().put("kind", "textMapping").put("raw", raw)
            .put("recognized", recognized).put("replacement", replacement)).getString("raw")
}
