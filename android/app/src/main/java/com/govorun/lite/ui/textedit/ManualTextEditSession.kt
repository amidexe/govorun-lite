package com.govorun.lite.ui.textedit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.R
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.model.stylization.StylizationClientOutcome
import com.govorun.lite.model.stylization.StylizationResult
import com.govorun.lite.model.stylization.StylizationSkipReason
import com.govorun.lite.shared.SharedDictationRules
import com.govorun.lite.stylization.ManualTextStyle
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.stylization.SelfHostedStylePresets
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.stylization.StylizationStylePreferences
import com.govorun.lite.stylization.StylizationCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class ManualTextEditSession(
    context: Context,
    private val scope: CoroutineScope,
    val source: String,
    private val editorPackage: String? = null,
    private var replace: ((String) -> Boolean)? = null,
) {
    private val app = context.applicationContext
    private val coordinator by lazy { StylizationCoordinator(app) }
    private var pending: Job? = null
    private var receipt: StylizationResult? = null
    private val text = source.trim()
    val minimum = ManualTextStyles.minimum(app)
    val maximum = SharedDictationRules.maximumCharacters
    private val characterCount = text.codePointCount(0, text.length)
    var tooShort by mutableStateOf(characterCount < minimum)
        private set
    val eligibleLength get() = !tooShort && characterCount <= maximum
    val usesOwnServer = ManualTextStyles.usesOwnServer(app)
    val styles = ManualTextStyles.catalog(app).sortedBy { if (it.fixesErrors) 0 else 1 }
    val shareStyles by lazy { styles.filterNot { it.id == ManualTextStyles.DICTATION } }
    private val sharePrefs by lazy { GovorunPreferences.of(app, "shared_text_styles") }
    private val shareKey get() = if (usesOwnServer) "own" else "govorun"
    fun preferredShareStyle(): ManualTextStyle {
        val last = sharePrefs.getString(shareKey, null)
        shareStyles.firstOrNull { it.id == last }?.let { return it }
        val configured = if (usesOwnServer) SelfHostedStylePresets.KEYBOARD_STYLE_PREFIX +
            StylizationServerPreferences.selectedStyle(app).removePrefix("custom:")
            else StylizationStylePreferences.selectedValue(app)
        return shareStyles.firstOrNull { it.id == configured } ?: shareStyles.first()
    }
    fun chooseForClipboard(style: ManualTextStyle) {
        sharePrefs.edit().putString(shareKey, style.id).apply()
        choose(style, copyUnchanged = true)
    }

    var networkRefusal by mutableStateOf(NetworkPolicy.activeRefusal(app))
        private set
    var available by mutableStateOf(ManualTextStyles.available(app))
        private set
    var busy by mutableStateOf(false)
        private set
    var preview by mutableStateOf<Preview?>(null)
        private set
    var notice by mutableStateOf<Int?>(null)
        private set

    data class Preview(val style: ManualTextStyle, val text: String)

    val canReplace get() = replace != null

    fun refresh() {
        networkRefusal = NetworkPolicy.activeRefusal(app)
        available = ManualTextStyles.available(app)
    }

    fun choose(style: ManualTextStyle, copyUnchanged: Boolean = false) {
        if (busy || !eligibleLength) return
        refresh()
        if (!available || usesOwnServer != ManualTextStyles.usesOwnServer(app) ||
            ManualTextStyles.catalog(app).none { it == style }) {
            notice = R.string.manual_edit_unavailable
            return
        }
        chooseAgain()
        busy = true
        pending = scope.launch {
            try {
                val response = coordinator.processManualEdit(text, style.id, editorPackage)
                receipt = response
                val edited = response.text.trim()
                when {
                    response.skipReason == StylizationSkipReason.SHORT_PHRASE -> tooShort = true
                    response.skipReason != null || response.usedFallback || edited.isBlank() ||
                        edited.codePointCount(0, edited.length) > maximum * 2 ->
                        notice = R.string.manual_edit_failed
                    edited == text && !copyUnchanged -> notice = R.string.manual_edit_short_result
                    else -> preview = Preview(style, source.takeWhile(Char::isWhitespace) +
                        edited + source.takeLastWhile(Char::isWhitespace))
                }
                if (preview == null) finishReceipt(false)
            } finally {
                busy = false
            }
        }
    }

    fun chooseAgain() {
        finishReceipt(false)
        preview = null
        notice = null
    }

    fun replaceResult(): Boolean {
        val value = preview?.text ?: return false
        if (replace?.invoke(value) == true) {
            finishReceipt(true)
            return true
        }
        loseTarget()
        return false
    }

    fun loseTarget() {
        if (replace == null) return
        replace = null
        notice = R.string.manual_edit_changed
    }

    fun copyResult(): Boolean {
        val value = preview?.text ?: return false
        val copied = runCatching {
            app.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(app.getString(R.string.manual_edit_title), value))
        }.isSuccess
        if (copied) finishReceipt(true) else notice = R.string.manual_edit_copy_failed
        return copied
    }

    fun close() {
        pending?.cancel()
        finishReceipt(false)
    }

    private fun finishReceipt(delivered: Boolean) {
        val result = receipt ?: return
        receipt = null
        val pass = result.outcomePass ?: return
        // The handoff may finish the Activity before its lifecycle can report.
        CoroutineScope(Dispatchers.IO).launch {
            coordinator.reportClientOutcome(pass,
                if (delivered) StylizationClientOutcome.DELIVERED else StylizationClientOutcome.INSERTION_FAILED,
                result.latencyBucket)
        }
    }
}
