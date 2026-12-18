package com.govorun.lite.shared

import android.content.res.AssetManager
import org.json.JSONObject

internal object SharedDictionary {
    fun evaluate(command: JSONObject): JSONObject = SharedBusiness.evaluate(JSONObject()
        .put("operation", "dictionary").put("command", command))

    private external fun applySpokenNative(assets: AssetManager, raw: String, text: String, regexEnabled: Boolean): String?

    fun applySpoken(assets: AssetManager, raw: String, text: String, regexEnabled: Boolean): String {
        SharedBusiness.requireAvailable()
        return applySpokenNative(assets, raw, text, regexEnabled) ?: apply(text, raw, true, regexEnabled)
    }

    fun validate(before: String, raw: String) {
        evaluate(JSONObject().put("kind", "validateEdit").put("before", before).put("raw", raw))
    }

    fun apply(text: String, raw: String, enabled: Boolean, regexEnabled: Boolean = false): String = evaluate(JSONObject()
        .put("kind", "apply").put("raw", raw).put("text", text).put("enabled", enabled)
        .put("regexEnabled", regexEnabled)).getString("text")
}
