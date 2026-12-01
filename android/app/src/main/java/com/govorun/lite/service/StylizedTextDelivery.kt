package com.govorun.lite.service

import com.govorun.lite.shared.SharedDictationDelivery

import com.govorun.lite.model.stylization.StylizationFallbackReason
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.model.stylization.StylizationResult
import com.govorun.lite.model.stylization.StylizationSkipReason
import com.govorun.lite.model.stylization.StylizationClientOutcome
import java.util.concurrent.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class StylizedTextDelivery(
    private val process: suspend (String, StylizationInputMode, String?) -> StylizationResult,
    private val insert: suspend (String) -> Boolean,
    private val reportClientOutcome: (String, StylizationClientOutcome, String) -> Unit,
    private val showFallback: () -> Unit,
    private val voiceMarkerMode: () -> String,
    private val recordInsertionFailure: () -> Unit,
    private val collectAttempt: suspend (suspend () -> Unit) -> Unit = { it() },
    private val insertImproved: (suspend (String, String) -> Boolean)? = null,
    private val rememberDictation: (String, String?, String?) -> Unit = { _, _, _ -> },
    private val applyDictionary: suspend (String) -> String = { it },
    private val onDelivered: (StylizationResult) -> Unit = {},
) {
    suspend fun deliver(
        text: String,
        inputMode: StylizationInputMode,
        appendVoiceMarker: Boolean = false,
        packageName: String? = null,
        plain: Boolean = false,
        timing: DictationTiming? = null,
        rememberOnInsertionFailure: Boolean = false,
    ) = collectAttempt {
        currentCoroutineContext().ensureActive()
        val original = applyDictionary(text)
        if (original.isEmpty()) return@collectAttempt
        timing?.process(original)
        val result = if (plain) StylizationResult(original, skipReason = StylizationSkipReason.STYLIZATION_DISABLED)
            else safelyProcess(original, inputMode, packageName)
        timing?.result(result.text.length)
        val marker = if (appendVoiceMarker) voiceMarkerMode() else "off"
        val plan = SharedDictationDelivery.prepare(result.text, original, marker,
            result.usedFallback, result.outcomePass != null, result.latencyBucket != "unknown")
        currentCoroutineContext().ensureActive()
        val improved = !result.usedFallback && result.text != original
        val inserted = plan.insert && attemptTextInsertion(insert = {
            if (improved && insertImproved != null) {
                val plain = SharedDictationDelivery.prepare(original, original, marker, false, false, false).text
                insertImproved.invoke(plan.text, plain)
            } else insert(plan.text)
        })
        if (plan.insert) timing?.insertionFinished()
        val effects = if (inserted) plan.success else plan.failure
        if (effects.recordFailure) recordInsertionFailure()
        val outcomePass = result.outcomePass
        if (outcomePass != null && effects.outcome != null) {
            val outcome = StylizationClientOutcome.entries.single { it.apiId == effects.outcome }
            reportClientOutcome(outcomePass, outcome, result.latencyBucket)
        }
        if (effects.showFallback) showFallback()
        if (inserted || (plan.insert && rememberOnInsertionFailure)) {
            rememberDictation(plan.text, original.takeIf { improved }, result.appliedStyle)
        }
        if (inserted) onDelivered(result)
    }

    /**
     * The local transcript is already complete when this boundary is entered.
     * An unexpected optional-processing failure therefore degrades to that
     * transcript instead of escaping and leaving the overlay in PROCESSING.
     * Lifecycle cancellation is different: the owning service is going away
     * and must not paste into a possibly unrelated editor.
     */
    private suspend fun safelyProcess(
        text: String,
        inputMode: StylizationInputMode,
        packageName: String?,
    ): StylizationResult = try {
        process(text, inputMode, packageName)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        StylizationResult(
            text = text,
            usedFallback = true,
            fallbackReason = StylizationFallbackReason.REQUEST_FAILED,
        )
    }
}
