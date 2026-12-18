// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.res.AssetManager
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Removes known tracking fields from a standalone web URL without rebuilding its other parts. */
internal class ClipboardLinkCleaner(
    private val globalFields: Set<String> = emptySet(),
    private val siteRules: List<SiteRule> = emptyList(),
    private val excludedSites: Set<String> = emptySet(),
) {
    data class SiteRule(
        val site: String,
        val path: String,
        val parameter: String,
        val value: String? = null,
    ) {
        fun matches(host: String, rawPath: String) = matchesSite(host, site) && rawPath.startsWith(path)
    }

    private val preserved = setOf(
        "ref", "ref_", "referer", "referrer", "partner", "partnerid", "promo", "promo_code", "gpromocode",
        "aff", "affid", "affiliate", "utm_affiliate", "tag", "ascsubtag", "subid", "referral",
        "id", "q", "t", "var", "lang", "page", "persistent_id", "story",
    )
    private val authorization = setOf(
        "sig", "signature", "hmac", "hash", "key-pair-id", "policy",
        "auth", "authorization", "auth_token", "code", "token", "state", "access_token", "accesstoken",
        "refresh_token", "id_token", "client_id", "code_challenge", "code_verifier", "response_type",
        "nonce", "samlrequest", "samlresponse", "relaystate", "session", "sessionid", "session_id",
        "session_token", "sso_token", "login_token", "ticket", "expires", "expiration", "exp",
        "redirect", "redirect_uri", "redirect_url", "return_to", "returnurl",
    )
    private val sensitivePaths = setOf(
        "account", "activate", "auth", "authentication", "authorize", "callback", "checkout", "confirm",
        "invite", "login", "log-in", "magic-link", "oauth", "oauth2", "oidc", "password", "password-reset",
        "payment", "pay", "reset-password", "saml", "session", "signin", "sign-in", "sso", "verify",
    )

    fun clean(text: String): String {
        if (!text.startsWith("https://", ignoreCase = true) && !text.startsWith("http://", ignoreCase = true)) return text
        val uri = try {
            URI(text)
        } catch (_: URISyntaxException) {
            return text
        }
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return text
        if (uri.rawUserInfo != null || host.substringBefore('.') in sensitivePaths ||
            uri.path.orEmpty().lowercase().split('/').any(sensitivePaths::contains) ||
            excludedSites.any { matchesSite(host, it) }) return text
        val query = uri.rawQuery ?: return text
        // Some endpoints treat a semicolon as another query separator.
        if (';' in query) return text
        val fields = query.split('&')
        val names = fields.map(::parameterName)
        val fragment = uri.rawFragment?.substringAfter('?').orEmpty()
        if (names.any(::authorizationField) || fragment.split('&').any { authorizationField(parameterName(it)) }) return text
        val matchingRules = siteRules.filter { it.matches(host, uri.rawPath) }
        val kept = fields.filterIndexed { index, field ->
            val name = names[index]
            name in preserved || (name !in globalFields && matchingRules.none {
                name == it.parameter && (it.value == null || it.value == decode(field.substringAfter('=', "")))
            })
        }
        if (kept.size == fields.size) return text

        val queryStart = text.indexOf('?')
        val queryEnd = queryStart + 1 + query.length
        return buildString(text.length) {
            append(text, 0, queryStart)
            if (kept.any(String::isNotEmpty)) {
                append('?')
                kept.joinTo(this, separator = "&")
            }
            append(text, queryEnd, text.length)
        }
    }

    private fun parameterName(field: String) = decode(field.substringBefore('=')).lowercase()

    private fun authorizationField(name: String) =
        name in authorization || name.startsWith("x-amz-") || name.startsWith("x-goog-")

    companion object {
        fun load(assets: AssetManager): ClipboardLinkCleaner {
            return try {
                val json = assets.open("licenses/clean-link/AdGuardQueryRules.json").bufferedReader().use { JSONObject(it.readText()) }
                val rules = json.getJSONArray("sites")
                ClipboardLinkCleaner(json.getJSONArray("global").strings(), List(rules.length()) { index ->
                    val rule = rules.getJSONObject(index)
                    SiteRule(rule.getString("site"), rule.getString("path"), rule.getString("parameter"),
                        rule.optString("value").takeIf(String::isNotEmpty))
                }, json.getJSONArray("excluded").strings())
            } catch (_: IOException) {
                ClipboardLinkCleaner()
            } catch (_: JSONException) {
                ClipboardLinkCleaner()
            }
        }

        private fun JSONArray.strings() = (0 until length()).mapTo(hashSetOf(), ::getString)

        private fun decode(value: String) = URLDecoder.decode(value, Charsets.UTF_8.name())

        private fun matchesSite(host: String, site: String): Boolean =
            if (site.endsWith(".*")) ".$host".contains(".${site.removeSuffix(".*")}.")
            else host == site || host.endsWith(".$site")
    }
}
