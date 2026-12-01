package com.govorun.lite.keyboard

import android.content.Context
import android.view.inputmethod.EditorInfo
import com.govorun.lite.model.stylization.StylizationClientOutcome
import com.govorun.lite.model.stylization.StylizationFallbackReason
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
        val status = when {
            result.skipReason == StylizationSkipReason.SHORT_PHRASE -> TextImprovementStatus.TOO_SHORT
            result.fallbackReason == StylizationFallbackReason.TEXT_TOO_LONG -> TextImprovementStatus.TOO_LONG
            result.fallbackReason == StylizationFallbackReason.NO_CHANGE -> TextImprovementStatus.UNCHANGED
            result.skipReason != null || result.fallbackReason == StylizationFallbackReason.TERMS_UPDATE_REQUIRED ->
                TextImprovementStatus.UNAVAILABLE
            result.usedFallback -> TextImprovementStatus.FAILED
            result.text == text -> TextImprovementStatus.UNCHANGED
            else -> TextImprovementStatus.OK
        }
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
