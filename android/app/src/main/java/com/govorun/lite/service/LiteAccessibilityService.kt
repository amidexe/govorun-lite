package com.govorun.lite.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.officialStylizationActive
import com.govorun.lite.diagnostics.AppLifecycleDiagnostics
import com.govorun.lite.diagnostics.LifecycleDiagnosticReason
import com.govorun.lite.stylization.LocalDiagnosticJournal
import java.util.concurrent.atomic.AtomicBoolean
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.stats.AndroidStatsRecorder
import com.govorun.lite.stats.StatsStore
import com.govorun.lite.stylization.StylizationCoordinator
import com.govorun.lite.transcriber.OfflineTranscriber
import com.govorun.lite.transcriber.PendingMicrophoneCapture
import com.govorun.lite.transcriber.VadRecorder
import com.govorun.lite.ui.MainActivity
import com.govorun.lite.util.AccessibilityFrameworkCrashGuard
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.AppLog
import com.govorun.lite.util.Haptics
import com.govorun.lite.settings.BirdClipboardPreferences
import com.govorun.lite.model.settings.BirdClipboardMode
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.RecordingModePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
/**
 * Accessibility dictation service shown while the IME is visible. Legacy
 * mode inserts pause-split local recognition immediately. Contextual tap and
 * hold modes collect those fragments, then stylize and insert the complete
 * phrase after confirmation. Text insertion uses InputMethod.commitText on
 * Android 13+ with an accessibility-node fallback.
 */
class LiteAccessibilityService : AccessibilityService() {

    companion object {
        var instance: LiteAccessibilityService? = null
            private set
        private const val TAG = "LiteAccessibility"

        /**
         * Used by [com.govorun.lite.util.Haptics] to dispatch haptic
         * feedback through our floating bubble — that view is alive
         * whenever the bubble is on screen, regardless of whether a
         * caller has an Activity context handy.
         */
        fun getBubbleViewIfAttached(): View? = instance?.bubbleOverlay?.getView()
    }

    private var bubbleOverlay: BubbleOverlayController? = null
    private var selectionEdit: SelectionEditControls? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var vadRecorder: VadRecorder? = null
    private val pendingMicrophone by lazy { PendingMicrophoneCapture(this, scope) }
    @Volatile private var isVadActive = false
    private var recordingUiMode = BubbleOverlayController.RecordingUiMode.LEGACY
    private var birdSession: BirdDictationDelivery? = null
    private var dictationTiming: DictationTiming? = null
    private val birdModel by lazy { BirdRecognitionModel(this, scope) }
    private val visibilityController by lazy {
        BubbleVisibilityController(
            service = this,
            overlay = { bubbleOverlay },
            isRecording = { isVadActive },
            recordingMode = { recordingUiMode },
            stopRecording = { stopVadRecording(silent = true) },
            editorInfo = ::currentEditorInfo,
            updateBirdModel = birdModel::update,
        )
    }

    private val inputMethodBridge by lazy { InputMethodBridgeFactory.create(this) }

    // Keep sub-second speech durations across fragments.
    @Volatile private var speechMillisRemainder: Long = 0L

    private val recordingLimit by lazy {
        RecordingLimitController(this, ::stopVadRecording, showNotice = { bubbleOverlay?.showNotice(it) })
    }

    private val speechGrace = RecordingSpeechGrace { bubbleOverlay?.setKeepScreenOnOverride(it) }

    private val screenOffReceiver = actionBroadcastReceiver(Intent.ACTION_SCREEN_OFF) {
        birdSession?.discard()
        selectionEdit?.close()
        stopVadRecording(silent = true)
    }

    // A retained IME can stay focused across unlock without a windows-changed event.
    private val userPresentReceiver = actionBroadcastReceiver(Intent.ACTION_USER_PRESENT) {
        visibilityController.update()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Contain known framework input-method bookkeeping failures.
        AccessibilityFrameworkCrashGuard.install()
        instance = this
        AppLifecycleDiagnostics.onConnected(this)

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            selectionEdit?.close()
            selectionEdit = SelectionEditOverlay(this, scope) { bubbleOverlay?.editAnchor() }
        }
        bubbleOverlay = BubbleOverlayController(this, bubbleCallbacks) { selectionEdit?.updatePosition() }.also {
            it.create(initiallyVisible = false)
        }

        registerActionReceiver(screenOffReceiver, Intent.ACTION_SCREEN_OFF)
        registerActionReceiver(userPresentReceiver, Intent.ACTION_USER_PRESENT)
        visibilityController.observeKeyboardSelection()
        birdModel.update(DictationSurfaceSettings.canShowFloatingBird(this))

        bubbleOverlay?.getView()?.post { visibilityController.update() }

        if (GigaAmModel.isInstalled(this)) {
            scope.launch(Dispatchers.IO) {
                try {
                    VadRecorder.warmUp(this@LiteAccessibilityService)
                    Log.i(TAG, "VAD pre-warmed")
                } catch (e: Exception) {
                    Log.w(TAG, "Pre-warm failed: ${e.message}")
                }
            }
        }
    }

    @RequiresApi(33)
    override fun onCreateInputMethod(): InputMethod = SelectionEditInput(this) { selectionEdit }

    private val cameraWindow by lazy { CameraVolumeWindow(this) }
    private val volumeKey by lazy {
        volumeKeyForDictation(
            this, bubbleCallbacks, visibilityController::canUseVolumeKey,
            startBirdHandsFree = ::startBirdHandsFree,
            activeWindow = { rootInActiveWindow?.windowId },
            cameraInForeground = { cameraWindow.isActive(visibilityController.currentForegroundPackage) },
        )
    }
    override fun onKeyEvent(event: android.view.KeyEvent): Boolean = volumeKey.onKeyEvent(event)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        visibilityController.onAccessibilityEvent(event)
        birdSession?.onEditorEvent(event)
        selectionEdit?.onEditorEvent(event)
    }

    private val textInserter by lazy {
        TextInserter(this, inputMethodBridge) { dictationTiming?.insertionFinished() }
    }
    private val stylizationCoordinator by lazy { StylizationCoordinator(this) }
    internal fun beginBirdDelivery(mode: BubbleOverlayController.RecordingUiMode): BirdDictationDelivery {
        birdSession?.discard()
        val clipboardMode = BirdClipboardPreferences.mode(this)
        val clipboard = if (clipboardMode != BirdClipboardMode.INSERT || BirdClipboardPreferences.isEnabled(this))
            BirdClipboardDelivery(this, inputMethodBridge::activeStatisticsEditor, clipboardMode) else null
        return BirdDictationDelivery(this, mode,
            { BirdInsertionTarget.current(this, inputMethodBridge.activeStatisticsEditor()) }, stylizationCoordinator, scope,
            paste = { value, target -> attemptTextInsertion(insert = { textInserter.insert(value, target, clipboard) },
                reportFailure = { Log.w(TAG, "Paste: editor operation failed (${it.javaClass.simpleName})") }) },
            fallback = { bubbleOverlay?.showStylizationFallback() },
            clipboard = clipboard,
        ).also { birdSession = it }
    }
    private fun currentEditorInfo() = resolveCurrentEditorInfo(this, inputMethodBridge)

    @SuppressLint("MissingPermission")
    private fun startVadRecording(
        uiMode: BubbleOverlayController.RecordingUiMode = BubbleOverlayController.RecordingUiMode.LEGACY,
    ) {
        // Keep ownership until onDone while a stopped recorder flushes its tail.
        if (isVadActive || vadRecorder != null || !DictationSurfaceSettings.supportsFloatingBird(this)) return
        recordingUiMode = uiMode
        // A one-time mic permission may be revoked between service sessions.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            AppLog.log(this, "Service: tap with revoked RECORD_AUDIO → opening MainActivity")
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            try { startActivity(intent) } catch (e: Exception) {
                Log.w(TAG, "Failed to open MainActivity from bubble tap: ${e.message}")
            }
            return
        }
        if (!GigaAmModel.isInstalled(this)) {
            Log.w(TAG, "GigaAM model not installed — cannot start recording")
            AppLog.log(this, "Service: start attempt, but model not installed")
            return
        }
        val deliverySession = beginBirdDelivery(uiMode)
        bubbleOverlay?.sessionStyle = deliverySession.style
        val recorder = VadRecorder(this)
        val recognitionFailed = AtomicBoolean(false)
        val silentCapture = AtomicBoolean(false)
        val timing = DictationTiming().also { dictationTiming = it }
        recorder.start(
            scope = scope,
            preparedCapture = pendingMicrophone.take(),
            transcriberProvider = { OfflineTranscriber.getInstance(this@LiteAccessibilityService, timing::model) },
            onRecordingDuration = timing::audio,
            onSilentCapture = { silentCapture.set(true) },
            minSilenceSeconds = Prefs.getPauseLengthSeconds(this, atEnd = true),
            onSegment = deliverySession::accept,
            onDone = { hadText ->
                val countDictation = hadText && birdSession === deliverySession && vadRecorder === recorder
                if (!hadText && birdSession === deliverySession && vadRecorder === recorder) {
                    val reason = when {
                        recognitionFailed.get() -> LifecycleDiagnosticReason.BIRD_RECOGNITION_FAILED
                        silentCapture.get() -> LifecycleDiagnosticReason.BIRD_NO_AUDIO
                        else -> LifecycleDiagnosticReason.BIRD_NO_TEXT
                    }
                    LocalDiagnosticJournal.record(this@LiteAccessibilityService, reason)
                }
                runRecordingCompletion(
                    complete = { deliverySession.finish(hadText, timing) },
                    restoreReady = {
                        if (birdSession === deliverySession) birdSession = null
                        if (vadRecorder === recorder) {
                            vadRecorder = null
                            isVadActive = false
                            bubbleOverlay?.setProcessing(false)
                            speechGrace.reset()
                            visibilityController.update()
                        }
                    },
                )
                if (countDictation && deliverySession.canCountDictation) {
                    AndroidStatsRecorder.create(this@LiteAccessibilityService)
                        .recordDictation(DictationSurface.BIRD)
                }
            },
            // Accumulate milliseconds so short phrases are not rounded away.
            onSpeechMillis = { millis ->
                speechMillisRemainder += millis
                val whole = speechMillisRemainder / 1000L
                if (whole > 0L) {
                    AndroidStatsRecorder.create(this@LiteAccessibilityService).addSeconds(whole)
                    speechMillisRemainder -= whole * 1000L
                }
            },
            onRecognitionMetric = { speechMillis, processingMillis, success ->
                if (!success) recognitionFailed.set(true)
                timing.recognized()
                AndroidStatsRecorder.create(this@LiteAccessibilityService).recordRecognitionPerformance(
                    speechMillis,
                    processingMillis,
                    success,
                )
            },
            onRecognitionStarted = timing::recognize,
            onSpeechActive = { active ->
                if (isVadActive && vadRecorder === recorder) speechGrace.onSpeechActive(active)
            },
        )
        if (!recorder.isActive) {
            birdSession?.discard()
            birdSession = null
            bubbleOverlay?.setRecording(false, uiMode)
            bubbleOverlay?.setProcessing(false)
            bubbleOverlay?.setKeepScreenOnOverride(false)
            Haptics.reject(this)
            AppLog.log(this, "Service: VAD start rejected; overlay restored to idle")
            return
        }
        vadRecorder = recorder
        isVadActive = true
        deliverySession.prepare()
        scope.launch(Dispatchers.IO) {
            AppLog.log(this@LiteAccessibilityService, "Service: VAD start (mode=$uiMode)")
            if (deliverySession.style?.enabled == true && officialStylizationActive(this@LiteAccessibilityService))
                GovorunAccountRepository.prepareOfficialStylePassesForUpcomingDictation()
        }
        scope.launch {
            recorder.firstAcceptedPcm?.await() ?: return@launch
            if (!isVadActive || vadRecorder !== recorder) return@launch
            Haptics.longPress(this@LiteAccessibilityService)
            bubbleOverlay?.setRecording(true, uiMode)
            Log.i(TAG, "VAD recording started")
            recorder.indicator?.observe {
                if (isVadActive && vadRecorder === recorder) bubbleOverlay?.showNotice(it)
            }
        }
        scheduleAutoStop()
    }

    private fun startBirdHandsFree(): (() -> Boolean)? {
        if (isVadActive || !visibilityController.canUseVolumeKey()) return null
        startVadRecording(BubbleOverlayController.RecordingUiMode.CONFIRM)
        val session = birdSession?.takeIf { isVadActive } ?: return null
        return stop@{
            if (!isVadActive || birdSession !== session) return@stop false
            stopVadRecording()
            true
        }
    }

    private fun stopVadRecording(silent: Boolean = false) {
        if (!isVadActive) return
        birdSession?.sealTarget()
        dictationTiming?.release()
        isVadActive = false
        // Graceful stop flushes the buffered tail, including the last word.
        vadRecorder?.stop()
        recordingLimit.cancel()
        speechGrace.reset()
        if (!silent) Haptics.doubleTap(this)
        if (birdSession?.deferred == true) {
            // Keep the processing indicator alive while the recorded tail finishes.
            bubbleOverlay?.finishRecordingAndStartProcessing()
        } else {
            bubbleOverlay?.setRecording(false)
            bubbleOverlay?.setKeepScreenOnOverride(false)
        }
        Log.i(TAG, "VAD recording stopped")
    }

    private fun cancelVadRecording() {
        if (!isVadActive) return
        isVadActive = false
        birdSession?.discard()
        birdSession = null
        vadRecorder?.cancel()
        vadRecorder = null
        recordingLimit.cancel()
        speechGrace.reset()
        bubbleOverlay?.setRecording(false, recordingUiMode)
        bubbleOverlay?.setProcessing(false)
        bubbleOverlay?.setKeepScreenOnOverride(false)
        Haptics.reject(this)
        AppLog.log(this, "Service: contextual recording cancelled")
        visibilityController.update()
    }

    private fun scheduleAutoStop() {
        recordingLimit.arm(
            officialReady = officialStylizationActive(this),
            streaming = birdSession?.deferred != true,
            selfHosted = com.govorun.lite.stylization.StylizationServerPreferences.mode(this) ==
                com.govorun.lite.stylization.StylizationServerMode.SELF_HOSTED,
            keepScreenOn = Prefs.isKeepScreenOnEnabled(this),
            fallbackMinutes = Prefs.getAutoStopMinutes(this),
        )
    }

    override fun onInterrupt() = AppLifecycleDiagnostics.onInterrupted(this)
    private val bubbleCallbacks = bubbleRecordingCallbacks(
        onTap = {
            if (isVadActive) {
                stopVadRecording()
            } else if (
                RecordingModePrefs.read(this@LiteAccessibilityService) ==
                RecordingModePrefs.REPEAT_TAP
            ) {
                startVadRecording(uiMode = BubbleOverlayController.RecordingUiMode.CONFIRM)
            } else {
                startVadRecording()
            }
        },
        onHoldStart = {
            startVadRecording(BubbleOverlayController.RecordingUiMode.HOLD)
        },
        onHoldStop = { silent -> if (silent) cancelVadRecording() else stopVadRecording() },
        onConfirm = { if (isVadActive) stopVadRecording() },
        onCancel = ::cancelVadRecording,
        isVadActive = { isVadActive },
        onPointerDown = { if (!isVadActive && vadRecorder == null) pendingMicrophone.prepare() },
        onPointerCancel = { pendingMicrophone.discard(scope) },
    )

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        selectionEdit?.close()
        // Wallpaper colour changes arrive here on API 31+. Rebuild the bubble
        // with a fresh DC-wrapped context so the new accent takes effect
        // without the user having to toggle the service.
        bubbleOverlay?.rebuild(initiallyVisible = visibilityController.isImeVisible)
    }

    /**
     * Called from Settings after the user moves the transparency slider — the
     * existing BubbleView picks up the new alpha immediately; no rebuild.
     */
    fun applyBubbleAlphaFromPrefs() {
        bubbleOverlay?.applyAlpha()
        refreshBirdSelection()
    }

    internal fun refreshBirdSelection() {
        selectionEdit?.refreshSelection()
    }

    internal fun showStylizationFallbackForTest() {
        bubbleOverlay?.showStylizationFallback()
        Haptics.reject(this)
    }

    internal fun showRecordingWarningForTest() = bubbleOverlay?.showNotice(R.string.stylization_recording_limit_warning)

    /**
     * Called from Settings after the user moves the size slider. Size changes
     * affect onMeasure() output, so we rebuild the bubble (same path as the
     * wallpaper-colour reaction) instead of trying to re-layout in place.
     */
    fun applyBubbleSizeFromPrefs() {
        bubbleOverlay?.applySize(initiallyVisible = visibilityController.isImeVisible)
    }

    /**
     * True when the bubble is currently painted on screen.
     */
    fun isBubbleVisible(): Boolean = bubbleOverlay?.isVisible() == true

    fun refreshDictationSurface() {
        if (!DictationSurfaceSettings.supportsFloatingBird(this)) {
            birdSession?.discard()
            cancelVadRecording()
            pendingMicrophone.discard(scope)
        }
        visibilityController.update()
    }

    fun isAlwaysShowEnabled(): Boolean = visibilityController.isAlwaysShowEnabled()

    fun toggleAlwaysShow() = visibilityController.toggleAlwaysShow()

    fun applyBubbleSideFromPrefs() { bubbleOverlay?.applySide() }

    fun applyBubbleEdgeMarginFromPrefs() { bubbleOverlay?.applyEdgeMargin() }

    fun applyBubbleThemeFromPrefs() =
        bubbleOverlay?.rebuild(initiallyVisible = visibilityController.isImeVisible)

    override fun onDestroy() {
        pendingMicrophone.discard(scope)
        instance = null
        AppLifecycleDiagnostics.onStopped(this)
        // Service destruction must never flush or insert a half-finished
        // phrase. It also has to release the process-wide recognition lease
        // before another Binder client can start.
        isVadActive = false
        volumeKey.reset()
        birdSession?.discard()
        vadRecorder?.cancel()
        vadRecorder = null
        recordingLimit.cancel()
        scope.cancel()
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(userPresentReceiver) } catch (_: Exception) {}
        visibilityController.destroy()
        selectionEdit?.close()
        selectionEdit = null
        speechGrace.reset()
        bubbleOverlay?.destroy()
        bubbleOverlay = null; super.onDestroy()
    }
}
