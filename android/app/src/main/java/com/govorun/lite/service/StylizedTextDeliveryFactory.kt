package com.govorun.lite.service

import android.content.Context
import com.govorun.lite.model.stylization.StylizationClientOutcome
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.model.stylization.StylizationResult
import com.govorun.lite.stylization.StylizationDiagnosticOutcome
import com.govorun.lite.stylization.StylizationDiagnosticReason
import com.govorun.lite.stylization.StylizationDiagnosticsStore
import com.govorun.lite.stylization.DiagnosticAttempt
import com.govorun.lite.util.VoiceMarkerPrefs
import com.govorun.lite.transcriber.Dictionary

internal fun createStylizedTextDelivery(
    context: Context,
    process: suspend (String, StylizationInputMode, String?) -> StylizationResult,
    insert: suspend (String) -> Boolean,
    reportClientOutcome: (String, StylizationClientOutcome, String) -> Unit,
    showFallback: () -> Unit,
    insertImproved: (suspend (String, String) -> Boolean)? = null,
    onDelivered: (StylizationResult) -> Unit = {},
    remember: (String, String?, String?) -> Unit = { text, original, style ->
        LastDictation.remember(context, text, original, style)
    },
    canRemember: () -> Boolean = { true },
): StylizedTextDelivery = StylizedTextDelivery(
    process = process,
    insert = insert,
    reportClientOutcome = reportClientOutcome,
    showFallback = showFallback,
    insertImproved = insertImproved,
    onDelivered = onDelivered,
    voiceMarkerMode = { VoiceMarkerPrefs.deliveryMarker(context) },
    applyDictionary = { Dictionary.applyReplacements(context, it) },
    collectAttempt = { action -> DiagnosticAttempt.collect(context, action) },
    rememberDictation = { text, original, appliedStyle ->
        if (canRemember()) remember(text, original, appliedStyle)
    },
    recordInsertionFailure = {
        StylizationDiagnosticsStore.record(
            context,
            StylizationDiagnosticOutcome.FALLBACK,
            StylizationDiagnosticReason.INSERTION_FAILED,
        )
    },
)

internal fun BubbleOverlayController.RecordingUiMode.stylizationInputMode(): StylizationInputMode = when (this) {
    BubbleOverlayController.RecordingUiMode.LEGACY -> StylizationInputMode.AUTO
    BubbleOverlayController.RecordingUiMode.CONFIRM -> StylizationInputMode.CONFIRM
    BubbleOverlayController.RecordingUiMode.HOLD -> StylizationInputMode.HOLD
}
