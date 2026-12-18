package com.govorun.lite.keyboard

import android.content.Context
import android.view.inputmethod.EditorInfo
import com.govorun.lite.model.stylization.StylizationClientOutcome
import com.govorun.lite.model.stylization.StylizationFallbackReason
import com.govorun.lite.model.stylization.StylizationResult
import com.govorun.lite.model.stylization.StylizationSkipReason
import com.govorun.lite.shared.SharedDictationRules
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.stylization.StylizationCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import ru.govorun.keyboard.TextImprovementResult
import ru.govorun.keyboard.TextImprovementStatus
import ru.govorun.keyboard.isKeyboardToolTextField

internal class KeyboardProofreader(context: Context) {
    private val app = context.applicationContext
    private val coordinator by lazy { StylizationCoordinator(context) }

    suspend fun improve(text: String, editor: EditorInfo, style: String?, deliver: suspend (TextImprovementResult) -> Boolean) {
        if (text.codePointCount(0, text.length) > SharedDictationRules.maximumCharacters) {
            deliver(TextImprovementResult(TextImprovementStatus.TOO_LONG))
            return
        }
        if (text.isBlank() || !isKeyboardToolTextField(editor)) {
            deliver(TextImprovementResult(TextImprovementStatus.FAILED))
            return
        }
        if (style != null && keyboardEditingStyles(app).none { it.id == style }) {
            deliver(TextImprovementResult(TextImprovementStatus.UNAVAILABLE))
            return
        }
        val selected = style ?: if (ManualTextStyles.usesOwnServer(app)) ManualTextStyles.DICTATION else ManualTextStyles.PROOFREAD
        val result = try {
            coordinator.processManualEdit(text, selected)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            deliver(TextImprovementResult(TextImprovementStatus.FAILED))
            return
        }
        val status = result.keyboardEditStatus(text)
        var accepted = false
        try {
            accepted = deliver(TextImprovementResult(status, result.text.takeIf { status == TextImprovementStatus.OK }))
        } finally {
            if (result.outcomePass != null) withContext(NonCancellable) {
                coordinator.reportClientOutcome(result.outcomePass,
                    if (accepted) StylizationClientOutcome.DELIVERED else StylizationClientOutcome.INSERTION_FAILED,
                    result.latencyBucket)
            }
        }
    }
}

internal fun StylizationResult.keyboardEditStatus(source: String): TextImprovementStatus {
    if (skipReason == StylizationSkipReason.SHORT_PHRASE) return TextImprovementStatus.TOO_SHORT
    if (skipReason != null) return TextImprovementStatus.UNAVAILABLE
    // Failures also carry the original text. Check the outcome before comparing the two strings.
    return when (fallbackReason) {
        StylizationFallbackReason.NO_CHANGE -> TextImprovementStatus.UNCHANGED
        StylizationFallbackReason.TEXT_TOO_LONG -> TextImprovementStatus.TOO_LONG
        StylizationFallbackReason.OFFLINE -> TextImprovementStatus.OFFLINE
        StylizationFallbackReason.TRANSPORT_FAILED -> TextImprovementStatus.CONNECTION_FAILED
        StylizationFallbackReason.SERVER_TIMEOUT -> TextImprovementStatus.TIMEOUT
        StylizationFallbackReason.SERVER_BUSY -> TextImprovementStatus.BUSY
        StylizationFallbackReason.SERVICE_UNAVAILABLE, StylizationFallbackReason.SERVER_UNAVAILABLE ->
            TextImprovementStatus.SERVICE_UNAVAILABLE
        StylizationFallbackReason.INVALID_RESPONSE -> TextImprovementStatus.INVALID_RESPONSE
        StylizationFallbackReason.TERMS_UPDATE_REQUIRED, StylizationFallbackReason.NOT_CONFIGURED,
        StylizationFallbackReason.ACCOUNT_STATE_CHANGED -> TextImprovementStatus.UNAVAILABLE
        StylizationFallbackReason.STYLE_PASS_RESERVE_EMPTY, StylizationFallbackReason.STYLE_PASS_RECOVERY_PENDING ->
            TextImprovementStatus.NOT_READY
        StylizationFallbackReason.REQUEST_FAILED, StylizationFallbackReason.STYLE_PASS_ISSUE_FAILED ->
            TextImprovementStatus.FAILED
        null -> when {
            usedFallback -> TextImprovementStatus.FAILED
            text.isBlank() -> TextImprovementStatus.INVALID_RESPONSE
            text.trim() == source.trim() -> TextImprovementStatus.UNCHANGED
            else -> TextImprovementStatus.OK
        }
    }
}
