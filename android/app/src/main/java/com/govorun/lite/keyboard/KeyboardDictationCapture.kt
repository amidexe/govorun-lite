package com.govorun.lite.keyboard

import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.service.DictationTiming
import com.govorun.lite.service.StreamingVoiceMarker
import com.govorun.lite.service.TranscriptDeliverySession
import com.govorun.lite.transcriber.VadRecorder
import kotlinx.coroutines.Job

internal class KeyboardDictationCapture(
    val editor: Long,
    val rulePackage: String,
    val mode: StylizationInputMode,
    val privateField: Boolean,
    val marker: StreamingVoiceMarker,
    val styleEligible: Boolean,
    var style: String?,
) {
    val streaming = mode == StylizationInputMode.AUTO
    val canChangeStyle get() = styleEligible && !streaming
    val transcript = TranscriptDeliverySession(deferred = !streaming)
    val timing = if (privateField) null else DictationTiming()
    var streamingRecognitionMillis = 0L
    var streamingInsertionNanos = 0L
    var streamingInsertionFailed = false
    var insertedStreamingText = false
    var improveOnRelease = false
    val insertedText = StringBuilder()
    var recorder: VadRecorder? = null
    var startup: Job? = null
    var meter: Job? = null
    var processing: Job? = null
    var streamingDelivery: Job? = null
    var fallback = false
    var stylingNotApplied = false
}
