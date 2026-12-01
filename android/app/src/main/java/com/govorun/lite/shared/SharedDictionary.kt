package com.govorun.lite.shared

import android.content.res.AssetManager
import org.json.JSONObject

internal object SharedDictionary {
    fun evaluate(command: JSONObject): JSONObject = SharedBusiness.evaluate(JSONObject()
        .put("operation", "dictionary").put("command", command))

    private external fun applySpokenNative(assets: AssetManager, raw: String, text: String): String?

    fun applySpoken(assets: AssetManager, raw: String, text: String): String {
        SharedBusiness.requireAvailable()
        return applySpokenNative(assets, raw, text) ?: apply(text, raw, true)
    }

    fun validate(raw: String) {
        evaluate(JSONObject().put("kind", "parse").put("raw", raw))
    }

    fun apply(text: String, raw: String, enabled: Boolean): String = evaluate(JSONObject()
        .put("kind", "apply").put("raw", raw).put("text", text).put("enabled", enabled)).getString("text")
}
