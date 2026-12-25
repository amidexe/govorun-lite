package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.govorun.lite.diagnostics.LifecycleDiagnosticReason
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.stylization.LocalDiagnosticJournal
import com.govorun.lite.stylization.StylizationCoordinator
import com.govorun.lite.stylization.PreparedStylesConnection
import com.govorun.lite.transcriber.Dictionary
import com.govorun.lite.util.VoiceMarkerPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Owns recognized speech up to delivery. Never rewrites a fragment in the external editor. */
internal class BirdDictationDelivery(
    private val service: AccessibilityService,
    mode: BubbleOverlayController.RecordingUiMode,
    private val currentTarget: () -> BirdInsertionTarget?,
    coordinator: StylizationCoordinator,
    private val scope: CoroutineScope,
    private val paste: (String, BirdInsertionTarget) -> Boolean,
    fallback: () -> Unit,
    private val clipboard: BirdClipboardDelivery? = null,
) {
    private val held = mode == BubbleOverlayController.RecordingUiMode.HOLD
    private val sourceInfo = currentTarget()?.takeIf { it.allowsProcessing }?.info
    val style = sourceInfo?.let { BirdRecordingStyle.start(service, it, held) }
    private var destination: BirdInsertionTarget? = null
    private var destinationStyle: BirdRecordingStyle? = null
    private var invalid = false
    private var discarded = false
    private var releaseTime: Long? = null
    private var targetFailureReported = false
    private val clipboardOnly = clipboard?.clipboardOnly == true
    private val marker = StreamingVoiceMarker(VoiceMarkerPrefs.deliveryMarker(service))
    private val transcript = TranscriptDeliverySession(
        clipboardOnly || clipboard?.usesClipboardPaste == true ||
            mode != BubbleOverlayController.RecordingUiMode.LEGACY || style?.enabled == true,
    )
    val deferred get() = transcript.deferred
    val canCountDictation get() = !discarded && (sourceInfo != null || clipboardOnly && clipboard?.canCopy() == true)
    private val prefix = StringBuilder()
    private var finalCaret: Pair<Int, Int>? = null
    private var textAtRelease: String? = null
    private val delivery = createStylizedTextDelivery(service,
        process = { text, _, _ ->
            coordinator.processDictationOverride(text, ManualTextStyles.DICTATION, destinationStyle?.app)
        },
        insert = ::insertFinal,
        reportClientOutcome = { pass, outcome, latency ->
            scope.launch(Dispatchers.IO) { coordinator.reportClientOutcome(pass, outcome, latency) }
        },
        showFallback = fallback,
        canRemember = ::canRemember,
    )

    private fun canRemember(): Boolean {
        if (sourceInfo == null || discarded || destination?.allowsProcessing == false) return false
        val current = currentTarget()
        return destination?.matches(current) != true || current?.allowsProcessing == true
    }
    private fun caret(target: AccessibilityNodeInfo?) = target?.takeIf {
        it.textSelectionStart >= 0 && it.textSelectionEnd >= 0
    }?.let { it.textSelectionStart to it.textSelectionEnd }

    fun onEditorEvent(event: AccessibilityEvent) {
        val released = releaseTime ?: return
        if (!deferred || invalid || event.eventTime <= released || event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        val node = destination?.node ?: return
        if (event.packageName != node.packageName) return
        val source = event.source ?: return
        if (source == node && source.refresh() && source.text?.toString() != textAtRelease) invalid = true
    }

    fun prepare() { if (style?.enabled == true) transcript.connection = PreparedStylesConnection(scope) }
    fun discard() { discarded = true; invalid = true; transcript.discard() }

    fun sealTarget() {
        if (releaseTime != null) return
        releaseTime = SystemClock.uptimeMillis()
        val target = currentTarget()
        destination = target
        if (target == null || target.password) { invalid = true; return }
        if (!deferred) return
        finalCaret = caret(target.node)
        textAtRelease = target.node?.text?.toString()
        if (style?.enabled == true && target.allowsProcessing) {
            destinationStyle = BirdRecordingStyle.start(service, target.info, held)
                ?.takeIf { it.automaticServer == style.automaticServer }
        }
    }

    private fun failedTarget() {
        if (discarded || targetFailureReported) return
        targetFailureReported = true
        LocalDiagnosticJournal.record(service, LifecycleDiagnosticReason.BIRD_INSERTION_UNAVAILABLE)
    }

    suspend fun accept(text: String) {
        transcript.accept(text)?.let { released ->
            marker.accept(released)?.let { chunk -> insertStream(Dictionary.applyReplacements(service, chunk)) }
        }
    }

    private fun insertStream(chunk: String, recoverOnFailure: Boolean = true) {
        if (discarded || chunk.isEmpty()) return
        val current = currentTarget()
        // Once a fragment is missing, keep the rest together so later pauses
        // cannot insert text ahead of the part waiting in the clipboard.
        val recovering = clipboard?.hasUninsertedTail == true
        val inserted = !recovering && current != null && !current.password && !invalid &&
            (releaseTime == null || destination?.matches(current) == true) && paste(chunk, current)
        if (canRemember() && current?.allowsProcessing != false) {
            if (prefix.isNotEmpty()) prefix.append(' ')
            prefix.append(chunk)
            LastDictation.remember(service, prefix.toString())
        }
        if (!inserted) failedTarget()
        clipboard?.record(chunk, inserted, recoverOnFailure || recovering)
    }

    private fun insertFinal(value: String): Boolean {
        if (discarded) return false
        if (clipboardOnly) return clipboard?.copyResult(value) == true
        val current = currentTarget()
        val target = destination
        val inserted = !invalid && current != null && !current.password && target != null &&
            target.matches(current) && (!target.allowsProcessing || current.allowsProcessing) &&
            (target.node == null || current.node?.text?.toString() == textAtRelease) &&
            (finalCaret == null || finalCaret == caret(current.node)) && paste(value, current)
        clipboard?.record(value, inserted)
        return inserted
    }

    suspend fun finish(hadText: Boolean, timing: DictationTiming? = null) {
        try {
            if (!hadText || discarded) return
            sealTarget()
            val text = transcript.complete()
            if (deferred && text != null) {
                val current = currentTarget()
                val targetUnavailable = invalid || current == null || current.password ||
                    destination?.matches(current) != true
                if (clipboardOnly && clipboard?.canCopy() != true) return
                if (targetUnavailable && !clipboardOnly) {
                    failedTarget()
                    if (clipboard?.canCopy() != true) {
                        if (canRemember()) {
                            val original = Dictionary.applyReplacements(service, text)
                            if (!discarded) LastDictation.remember(service, original)
                        }
                        return
                    }
                }
                val improve = !targetUnavailable && current.allowsProcessing &&
                    destinationStyle?.takeIf { it.enabled }
                        ?.let { it == BirdRecordingStyle.start(service, current.info, held) } == true
                transcript.deliver {
                    delivery.deliver(text, StylizationInputMode.CONFIRM, appendVoiceMarker = true,
                        plain = !improve,
                        timing = timing, rememberOnInsertionFailure = true)
                }
            } else {
                text?.let { marker.accept(it)?.let { chunk -> insertStream(Dictionary.applyReplacements(service, chunk)) } }
                marker.flush(true)?.let { insertStream(Dictionary.applyReplacements(service, it)) }
                marker.suffix(true)?.let { insertStream(it, recoverOnFailure = false) }
            }
            if (!discarded) clipboard?.publish()
        } finally { transcript.connection?.close() }
    }
}
