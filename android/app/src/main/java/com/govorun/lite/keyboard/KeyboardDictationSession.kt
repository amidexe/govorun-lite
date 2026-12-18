package com.govorun.lite.keyboard

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import com.govorun.lite.R
import com.govorun.lite.BuildConfig
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.officialStylizationActive
import com.govorun.lite.diagnostics.LifecycleDiagnosticReason
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.model.stylization.StylizationFallbackReason
import com.govorun.lite.service.LastDictation
import com.govorun.lite.service.RecordingLimitController
import com.govorun.lite.service.RecordingSpeechGrace
import com.govorun.lite.service.StreamingVoiceMarker
import com.govorun.lite.service.createStylizedTextDelivery
import com.govorun.lite.service.shouldKeepDictationScreenOn
import com.govorun.lite.stats.AndroidStatsRecorder
import com.govorun.lite.stats.StatsStore
import com.govorun.lite.stylization.DiagnosticAttempt
import com.govorun.lite.stylization.LocalDiagnosticJournal
import com.govorun.lite.stylization.PreparedStylesConnection
import com.govorun.lite.stylization.StylizationStylePreferences
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.stylization.StylizationCoordinator
import com.govorun.lite.stylization.StylizationDiagnosticOutcome
import com.govorun.lite.stylization.StylizationDiagnosticReason
import com.govorun.lite.stylization.StylizationDiagnosticState
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.transcriber.Dictionary
import com.govorun.lite.transcriber.OfflineTranscriber
import com.govorun.lite.transcriber.PendingMicrophoneCapture
import com.govorun.lite.transcriber.RecognitionSessionCoordinator
import com.govorun.lite.transcriber.VadRecorder
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.RecordingModePrefs
import com.govorun.lite.util.VoiceMarkerPrefs
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ru.govorun.keyboard.DictationInsertionKind
import ru.govorun.keyboard.DICTATION_STYLE_OFF
import ru.govorun.keyboard.DictationTrigger
import ru.govorun.keyboard.KeyboardDictationHaptic
import ru.govorun.keyboard.VoicePhase

/** Adapts the same capture, recognition and text processing used by the bird to an IME editor. */
internal class KeyboardDictationSession(
    private val context: Context,
    private val stats: AndroidStatsRecorder,
    private val render: (VoicePhase, String, Boolean, Boolean, Boolean) -> Unit,
    private val insert: suspend (Long, String, DictationInsertionKind, String?) -> Boolean,
    private val speech: (Boolean) -> Unit = {},
    private val level: (Float, Boolean) -> Unit,
    private val haptic: (KeyboardDictationHaptic) -> Unit,
    private val notice: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = PendingMicrophoneCapture(context, scope)
    private val limit = RecordingLimitController(
        context, stopRecording = { stop() }, showNotice = { notice(context.getString(it)) },
        warningFeedback = { haptic(KeyboardDictationHaptic.CONFIRM) },
    )
    private val coordinator by lazy { StylizationCoordinator(context) }
    private var preparedEditor: Long? = null
    private var current: KeyboardDictationCapture? = null
    private var status = "Готово"
    private var speechActive = false
    private val speechGrace = RecordingSpeechGrace {
        speechActive = it
        updateScreen()
    }

    private var phase = VoicePhase.READY
        private set
    private val active get() = current != null
    private val capturing get() = phase == VoicePhase.LISTENING

    fun prepare(editor: Long, target: EditorInfo) {
        if (active || preparedEditor != null || cancelledKeyboardRecording.get() != null) return
        if (keyboardDictationUnavailable(context, target) != null) return
        preparedEditor = editor
        pending.prepare()
    }

    fun discardPreparation() {
        preparedEditor = null
        pending.discard(scope)
    }

    fun start(editor: Long, target: EditorInfo, source: ParcelFileDescriptor?,
              trigger: DictationTrigger, style: String?) {
        if (active) {
            source?.close()
            return
        }
        val reader = keyboardRecordedAudio
        val failure = keyboardDictationUnavailable(context, target)
        if (failure != null || (source != null && (!BuildConfig.DEBUG || reader == null))) {
            source?.close()
            discardPreparation()
            show(VoicePhase.ERROR, failure ?: "Не удалось распознать звук")
            return
        }
        val privateField = target.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 ||
            ru.govorun.keyboard.isKeyboardLookup(target)
        val allowRecordedStyle = source != null && reader?.allowStyles == true
        val styleEligible = allowsAutomaticStyle(context, target, StylizationStylePreferences.autoImprovementExclusions(context))
        val explicitStyle = style?.takeIf { id ->
            id != DICTATION_STYLE_OFF && styleEligible && (source == null || allowRecordedStyle) && validStyle(id)
        }
        val mode = when {
            trigger != DictationTrigger.TAP -> StylizationInputMode.HOLD
            explicitStyle != null || source != null || RecordingModePrefs.read(context) == RecordingModePrefs.REPEAT_TAP ->
                StylizationInputMode.CONFIRM
            else -> StylizationInputMode.AUTO
        }
        val session = KeyboardDictationCapture(editor, com.govorun.lite.stylization.DictationAppRules.target(context, target), mode, privateField,
            StreamingVoiceMarker(VoiceMarkerPrefs.deliveryMarker(context)), styleEligible && source == null, explicitStyle)
        if (!styleEligible || privateField || (source != null && !allowRecordedStyle) || style == DICTATION_STYLE_OFF) {
            session.transcript.markPlain()
        }
        current = session
        if (source != null && reader != null) {
            discardPreparation()
            recognizeAudio(session, source, reader)
            return
        }

        show(VoicePhase.CONNECTING, "Готовлю запись…")
        val startup = scope.launch(start = CoroutineStart.LAZY) {
            // Cancellation stops the microphone immediately, but the old worker still owns the engine
            // until its cleanup finishes. A new tap can arrive during that interval.
            cancelledKeyboardRecording.get()?.join()
            if (current === session) startMicrophone(session)
        }
        session.startup = startup
        startup.start()
    }

    private fun startMicrophone(session: KeyboardDictationCapture) {
        val prepared = if (preparedEditor == session.editor) pending.take() else null
        discardPreparation()
        val recorder = VadRecorder(context)
        var modelPreparationFailed = false
        val recognitionFailed = AtomicBoolean(false)
        val silentCapture = AtomicBoolean(false)
        recorder.start(
            scope = scope,
            preparedCapture = prepared,
            transcriberProvider = {
                // The recorder already buffers PCM while the model files are being installed.
                if (!GigaAmModel.isInstalled(context)) {
                    try {
                        GigaAmModel.ensureInstalled(context)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        modelPreparationFailed = true
                        throw error
                    }
                }
                OfflineTranscriber.getInstance(context) { millis, cached ->
                    session.timing?.model(millis, cached)
                }
            },
            minSilenceSeconds = Prefs.getPauseLengthSeconds(context, atEnd = true),
            onSilentCapture = { silentCapture.set(true) },
            onSegment = { text -> if (current === session) accept(session, text) },
            onDone = { hadText ->
                if (current === session) {
                    when {
                        modelPreparationFailed -> {
                            LocalDiagnosticJournal.record(context, LifecycleDiagnosticReason.KEYBOARD_RECOGNITION_FAILED)
                            haptic(KeyboardDictationHaptic.REJECT)
                            finish(session, VoicePhase.ERROR, "Не удалось подготовить распознавание")
                        }
                        phase == VoicePhase.CONNECTING && !hadText -> microphoneFailed(session, recognitionFailed.get())
                        else -> {
                            if (!hadText) {
                                val reason = when {
                                    recognitionFailed.get() -> LifecycleDiagnosticReason.KEYBOARD_RECOGNITION_FAILED
                                    silentCapture.get() -> LifecycleDiagnosticReason.KEYBOARD_NO_AUDIO
                                    else -> LifecycleDiagnosticReason.KEYBOARD_NO_TEXT
                                }
                                LocalDiagnosticJournal.record(context, reason)
                            }
                            session.processing = scope.launch { complete(session, hadText) }
                        }
                    }
                }
            },
            onSpeechMillis = stats::addSpeechMillis,
            onSpeechActive = { active ->
                if (current === session && capturing) { speechGrace.onSpeechActive(active); speech(active) }
            },
            onRecognitionMetric = { speech, elapsed, success ->
                if (!success) recognitionFailed.set(true)
                if (session.streaming && success) session.streamingRecognitionMillis += elapsed
                session.timing?.recognized()
                stats.recordRecognitionPerformance(speech, elapsed, success)
            },
            onRecognitionStarted = { session.timing?.recognize() },
            onRecordingDuration = { millis ->
                session.timing?.release()
                session.timing?.audio(millis)
            },
            measureInputLevel = true,
        )
        if (!recorder.isActive) {
            microphoneFailed(session)
            return
        }
        session.recorder = recorder
        val firstPcm = recorder.firstAcceptedPcm
        session.startup = scope.launch {
            val started = try {
                firstPcm != null && withTimeoutOrNull(MICROPHONE_READY_TIMEOUT_MS) {
                    firstPcm.await()
                    true
                } == true
            } catch (_: CancellationException) {
                ensureActive()
                false
            }
            if (current !== session || phase != VoicePhase.CONNECTING) return@launch
            if (started) signalRecordingStarted(session) else microphoneFailed(session)
        }
    }

    private fun microphoneFailed(session: KeyboardDictationCapture, recognitionFailed: Boolean = false) {
        val reason = if (recognitionFailed) LifecycleDiagnosticReason.KEYBOARD_RECOGNITION_FAILED
        else LifecycleDiagnosticReason.KEYBOARD_RECORDING_START_FAILED
        LocalDiagnosticJournal.record(context, reason)
        trackCancelledKeyboardRecording(session.recorder?.cancel())
        haptic(KeyboardDictationHaptic.REJECT)
        finish(session, VoicePhase.ERROR, context.getString(R.string.notice_recording_start_failed))
    }

    private fun signalRecordingStarted(session: KeyboardDictationCapture) {
        haptic(KeyboardDictationHaptic.START)
        show(VoicePhase.LISTENING, "Слушаю…")
        val recorder = session.recorder
        if (recorder != null) session.meter = scope.launch {
            launch { recorder.indicator?.observe { if (current === session && capturing) notice(it) } }
            val meter = KeyboardRecordingMeter(level)
            while (current === session && capturing) {
                meter.sample(recorder.inputLevel, recorder.bluetoothInput)
                delay(48)
            }
        }
        val official = !session.transcript.plain && officialStylizationActive(context)
        if (!session.streaming && !session.transcript.plain) {
            session.transcript.connection = PreparedStylesConnection(scope)
            if (official) scope.launch(Dispatchers.IO) {
                GovorunAccountRepository.prepareOfficialStylePassesForUpcomingDictation()
            }
        }
        limit.arm(
            officialReady = official,
            streaming = session.streaming,
            selfHosted = StylizationServerPreferences.mode(context) == StylizationServerMode.SELF_HOSTED,
            keepScreenOn = Prefs.isKeepScreenOnEnabled(context),
            fallbackMinutes = Prefs.getAutoStopMinutes(context),
        )
    }

    private fun validStyle(id: String) = id == ManualTextStyles.DICTATION || keyboardEditingStyles(context).any { it.id == id }

    fun setStyle(style: String) {
        val session = current ?: return
        if ((!capturing && phase != VoicePhase.CONNECTING) || !session.canChangeStyle) return
        if (style == DICTATION_STYLE_OFF || validStyle(style)) session.style = style
    }

    fun stop(improve: Boolean = false) {
        discardPreparation()
        val session = current ?: return
        if (!capturing && phase != VoicePhase.CONNECTING) {
            if (phase == VoicePhase.PROCESSING) updateScreen()
            return
        }
        val recorder = session.recorder
        if (recorder == null) {
            finish(session, VoicePhase.READY, "Отменено")
            return
        }
        session.improveOnRelease = improve && session.canChangeStyle && !session.privateField
        session.startup?.cancel()
        limit.cancel()
        session.timing?.release()
        recorder.stop()
        haptic(KeyboardDictationHaptic.CONFIRM)
        show(VoicePhase.PROCESSING, "Обрабатываю…")
        speechGrace.reset()
    }

    fun cancel() {
        discardPreparation()
        val session = current ?: return
        finish(session, VoicePhase.READY, "Отменено")
        trackCancelledKeyboardRecording(session.recorder?.cancel())
        session.processing?.cancel()
        session.streamingDelivery?.cancel()
    }

    fun close() {
        cancel()
        scope.cancel()
    }

    private fun accept(session: KeyboardDictationCapture, text: String) {
        val fragment = session.transcript.accept(text) ?: return
        queueDelivery(session) { stream(session, session.marker.accept(fragment)) }
    }

    private fun queueDelivery(session: KeyboardDictationCapture, action: suspend () -> Unit) {
        val previous = session.streamingDelivery
        session.streamingDelivery = scope.launch {
            previous?.join()
            if (current === session) action()
        }
    }

    private suspend fun complete(session: KeyboardDictationCapture, hadText: Boolean) {
        if (current !== session) return
        limit.cancel()
        show(VoicePhase.PROCESSING, "Обрабатываю…")
        try {
            session.streamingDelivery?.join()
            if (!hadText || current !== session) return
            val finalText = session.transcript.complete()
            if (session.streaming) {
                finalText?.let { stream(session, session.marker.accept(it)) }
                stream(session, session.marker.flush(true))
                val suffixKind = if (session.insertedStreamingText) DictationInsertionKind.SUFFIX
                else DictationInsertionKind.UNTRACKED
                stream(session, session.marker.suffix(true), suffixKind)
                if (current === session && session.timing != null) DiagnosticAttempt.collect(context) {
                    session.timing.recordStreaming(session.streamingRecognitionMillis, session.streamingInsertionNanos / 1_000_000)
                    if (session.streamingInsertionFailed) DiagnosticAttempt.current?.record(StylizationDiagnosticState(
                        StylizationDiagnosticOutcome.FALLBACK, StylizationDiagnosticReason.INSERTION_FAILED,
                    ))
                }
            } else if (finalText != null) {
                deliverParagraph(session, finalText)
            }
        } finally {
            val countDictation = hadText && current === session && !session.privateField
            val status = when {
                !hadText -> "Речь не распознана"
                session.fallback -> context.getString(R.string.stylization_fallback_processing_unavailable)
                else -> "Готово"
            }
            finish(session, VoicePhase.READY, status, session.stylingNotApplied)
            if (countDictation) stats.recordDictation(DictationSurface.KEYBOARD)
        }
    }

    private suspend fun deliverParagraph(session: KeyboardDictationCapture, text: String) {
        val style = session.style?.takeUnless { it == DICTATION_STYLE_OFF }
            ?: ManualTextStyles.DICTATION.takeIf { session.improveOnRelease }
        val plain = style == null && (session.transcript.plain || session.style == DICTATION_STYLE_OFF)
        val delivery = createStylizedTextDelivery(
            context = context,
            process = { text, mode, _ ->
                if (style != null) coordinator.processDictationOverride(text, style, session.rulePackage)
                else coordinator.processAutomaticDictation(text, mode, session.rulePackage)
            },
            insert = { deliver(session, it) },
            insertImproved = { revised, original -> deliver(session, revised, original = original) },
            reportClientOutcome = { pass, outcome, latency ->
                scope.launch(Dispatchers.IO) { coordinator.reportClientOutcome(pass, outcome, latency) }
            },
            showFallback = { session.fallback = true },
            remember = { text, original, applied -> LastDictation.remember(context, text, original ?: text, applied) },
            canRemember = { current === session && !session.privateField },
            onDelivered = { result ->
                session.stylingNotApplied = result.usedFallback &&
                    result.fallbackReason != StylizationFallbackReason.NO_CHANGE
            },
        )
        session.transcript.deliver {
            delivery.deliver(text, session.mode, appendVoiceMarker = true,
                plain = plain,
                timing = session.timing)
        }
    }

    private suspend fun stream(session: KeyboardDictationCapture, text: String?, kind: DictationInsertionKind = DictationInsertionKind.FRAGMENT) {
        if (text == null) return
        val value = Dictionary.applyReplacements(context, text)
        if (value.isEmpty()) return
        deliver(session, value, kind)
    }

    private suspend fun deliver(session: KeyboardDictationCapture, text: String, kind: DictationInsertionKind = DictationInsertionKind.FINAL, original: String? = null): Boolean {
        if (text.isEmpty() || current !== session) return false
        val insertionStarted = if (session.streaming && session.timing != null) SystemClock.elapsedRealtimeNanos() else null
        val inserted = insert(session.editor, text, kind, original)
        if (inserted && session.streaming && !session.privateField) {
            if (session.insertedText.isNotEmpty() && !session.insertedText.last().isWhitespace() && !text.startsWith('\n')) session.insertedText.append(' ')
            session.insertedText.append(text)
            LastDictation.remember(context, session.insertedText.toString())
        }
        if (inserted && kind == DictationInsertionKind.FRAGMENT) session.insertedStreamingText = true
        if (insertionStarted != null) {
            session.streamingInsertionNanos += SystemClock.elapsedRealtimeNanos() - insertionStarted
            session.streamingInsertionFailed = session.streamingInsertionFailed || !inserted
        } else session.timing?.insertionFinished()
        if (inserted) stats.addWords(StatsStore.countWords(text))
        return inserted
    }

    private fun recognizeAudio(session: KeyboardDictationCapture, source: ParcelFileDescriptor, reader: KeyboardRecordedAudio) {
        show(VoicePhase.PROCESSING, "Обрабатываю…")
        session.processing = scope.launch {
            val lease = RecognitionSessionCoordinator.process.acquirePrimary()
            if (lease == null) {
                source.close()
                finish(session, VoicePhase.ERROR, "Распознавание уже занято")
                return@launch
            }
            try {
                session.timing?.release()
                val text = withContext(Dispatchers.IO) {
                    reader.recognize(context, session, source)
                }
                if (current === session) {
                    accept(session, text)
                    complete(session, text.isNotBlank())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                finish(session, VoicePhase.ERROR, "Не удалось распознать звук")
            } finally {
                runCatching { source.close() }
                RecognitionSessionCoordinator.process.release(lease)
            }
        }
    }

    private fun finish(session: KeyboardDictationCapture, next: VoicePhase, message: String, stylingNotApplied: Boolean = false) {
        if (current !== session) return
        current = null
        session.startup?.cancel()
        session.meter?.cancel()
        limit.cancel()
        session.transcript.discard()
        show(next, message, stylingNotApplied)
        speechGrace.reset()
    }

    private fun show(next: VoicePhase, message: String, stylingNotApplied: Boolean = false) {
        phase = next
        status = message
        updateScreen(stylingNotApplied)
    }

    private fun updateScreen(stylingNotApplied: Boolean = false) {
        val keep = shouldKeepDictationScreenOn(
            context,
            recording = capturing,
            processing = phase == VoicePhase.PROCESSING && current?.streaming == false,
            speechActive = speechActive,
        )
        render(phase, status, keep, current?.canChangeStyle == true, stylingNotApplied)
    }
}
