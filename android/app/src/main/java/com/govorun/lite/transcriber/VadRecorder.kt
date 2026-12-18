package com.govorun.lite.transcriber

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.govorun.lite.util.Prefs
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Buffered microphone → shared VAD → ordered recognition. */
class VadRecorder(private val context: Context) {

    companion object {
        private const val TAG = "VadRecorder"
        internal const val SAMPLE_RATE = 16000
        internal const val VAD_WINDOW_SIZE = 512
        private const val VAD_MODEL_ASSET = "silero_vad.onnx"
        private const val SEGMENT_QUEUE_CAPACITY = 8
        internal const val MAX_SPEECH_SEGMENT_SECONDS = 30.0f

        // Signed PCM16 noise below -66 dBFS can be present on an otherwise silent microphone.
        internal fun hasMicrophoneSignal(pcm: ByteArray): Boolean {
            for (i in 1 until pcm.size step 2) {
                val sample = (pcm[i].toInt() shl 8) or (pcm[i - 1].toInt() and 0xff)
                if (sample >= 16 || sample <= -16) return true
            }
            return false
        }

        // Reuse VAD between sessions; microphone capture never waits for it.
        @Volatile private var sharedVad: Vad? = null
        @Volatile private var sharedMinSilenceSeconds: Float = 0f
        private val vadLock = Any()

        fun warmUp(context: Context) {
            getOrBuildVad(context, Prefs.getPauseLengthSeconds(context, atEnd = true))
        }

        internal fun createSessionVad(context: Context, minSilenceSeconds: Float,
            minSpeechSeconds: Float = 0.25f, threshold: Float = 0.5f): Vad =
            synchronized(vadLock) { buildVad(context, minSilenceSeconds, minSpeechSeconds, threshold) }

        // Pause changes require a new native VAD.
        fun getOrBuildVad(context: Context, minSilenceSeconds: Float): Vad =
            synchronized(vadLock) {
                val existing = sharedVad
                if (existing != null && sharedMinSilenceSeconds == minSilenceSeconds) {
                    existing
                } else {
                    existing?.release()
                    val fresh = buildVad(context, minSilenceSeconds)
                    sharedVad = fresh
                    sharedMinSilenceSeconds = minSilenceSeconds
                    fresh
                }
            }

        private fun buildVad(context: Context, minSilenceSeconds: Float,
            minSpeechSeconds: Float = 0.25f, threshold: Float = 0.5f): Vad {
            // The native loader terminates the process when the bundled asset is missing.
            context.assets.open(VAD_MODEL_ASSET).use { model ->
                check(model.read() >= 0) { "Empty bundled voice activity model" }
            }
            val sileroConfig = SileroVadModelConfig(
                model = VAD_MODEL_ASSET,
                threshold = threshold,
                minSilenceDuration = minSilenceSeconds,
                minSpeechDuration = minSpeechSeconds,
                windowSize = VAD_WINDOW_SIZE,
                maxSpeechDuration = MAX_SPEECH_SEGMENT_SECONDS
            )
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = sileroConfig,
                tenVadModelConfig = TenVadModelConfig(),
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            return Vad(context.assets, vadConfig)
        }
    }

    @Volatile var isActive = false
        private set
    private var recognitionLease: RecognitionSessionArbiter.Lease? = null
    private var job: Job? = null
    @Volatile private var microphone: MicrophoneCapture? = null
    internal val indicator get() = microphone?.indicator
    internal val bluetoothInput get() = microphone?.bluetoothInput == true
    internal val firstAcceptedPcm get() = microphone?.firstAcceptedPcm
    @Volatile private var stopRequested = false
    @Volatile internal var inputLevel = 0f
        private set
    // Explicit cancel differs from stop: stop flushes and delivers the tail,
    // cancel releases the microphone but discards every queued or in-flight
    // result. This is required by the tap-to-confirm overlay's cross button.
    @Volatile private var discardOutput = false


    fun start(
        scope: CoroutineScope,
        transcriberProvider: suspend () -> Transcriber,
        onSegment: suspend (String) -> Unit,
        // Always called after recognition, including empty recordings.
        onDone: suspend (hadText: Boolean) -> Unit = {},
        // Accumulate milliseconds so short segments are not rounded away.
        onSpeechMillis: (Long) -> Unit = {},
        // Daily performance buckets contain no audio or text.
        onRecognitionMetric: (speechMillis: Long, processingMillis: Long, success: Boolean) -> Unit =
            { _, _, _ -> },
        onRecognitionStarted: () -> Unit = {},
        onRecordingDuration: (Long) -> Unit = {},
        // Notify only on speech/silence transitions.
        onSpeechActive: (Boolean) -> Unit = {},
        // Dictionary capture can override the normal pause threshold.
        minSilenceSeconds: Float = Prefs.getPauseLengthSeconds(context, atEnd = true),
        preparedCapture: MicrophoneCapture? = null,
        onSilentCapture: (() -> Unit)? = null,
        measureInputLevel: Boolean = false,
    ) {
        if (isActive) { preparedCapture?.discard(scope); return }
        val lease = RecognitionSessionCoordinator.process.acquirePrimary() ?: run { preparedCapture?.discard(scope); return }
        recognitionLease = lease
        isActive = true
        stopRequested = false
        discardOutput = false
        inputLevel = 0f

        val input = preparedCapture ?: MicrophoneCapture.open(context, scope)
        if (input == null) { isActive = false; releaseRecognitionLease(); return }
        microphone = input
        // Pointer-down can prepare a microphone for a gesture that never becomes dictation.
        input.confirm(context)
        val windowBytes = VAD_WINDOW_SIZE * 2
        Log.i(TAG, "VAD recording started (mic capturing)")

        job = scope.launch(Dispatchers.IO) {
            val capture = input.capture
            val vad = try {
                getOrBuildVad(context, minSilenceSeconds)
            } catch (error: Exception) {
                Log.e(TAG, "VAD initialization failed: ${error.message}")
                onRecognitionMetric(0, 0, false)
                releaseRecognitionLease()
                input.close()
                this@VadRecorder.microphone = null
                withContext(NonCancellable + Dispatchers.Main) { onDone(false) }
                this@VadRecorder.isActive = false
                stopRequested = false
                return@launch
            }
            // All access to the shared native VAD uses the same lock.
            try { synchronized(vadLock) { vad.reset() } } catch (e: Exception) { Log.w(TAG, "vad.reset failed: ${e.message}") }

            val segmentChannel = Channel<ByteArray>(capacity = SEGMENT_QUEUE_CAPACITY)

            val readerJob = launch {
                // The cutting is shared with Echo's recognition (SpeechSegmenter): this loop only feeds the microphone in
                // and sends the segments on.
                val segmenter = SpeechSegmenter(vad)
                var capturedBytes = 0L
                var receivedSignal = onSilentCapture == null
                // Tracks isSpeechDetected() across windows so we only emit
                // edge events to onSpeechActive (start of speech, end of
                // speech). Initial false matches VAD's post-reset state.
                var prevSpeechDetected = false

                suspend fun send(segments: List<SpeechSegmenter.Segment>) {
                    for (segment in segments) {
                        segmentChannel.send(segment.pcm)
                        // Report this segment's duration in milliseconds. Short
                        // phrases (~700ms «ага») would round to 0 seconds and
                        // disappear if we converted here — accumulator on the
                        // caller side preserves them.
                        val millis = segment.speechSamples * 1000L / SAMPLE_RATE
                        if (millis > 0L) onSpeechMillis(millis)
                    }
                }

                try {
                    for (pcmWindow in capture.frames) {
                        if (measureInputLevel) inputLevel = pcmRecordingLevel(pcmWindow)
                        capturedBytes += pcmWindow.size
                        if (!receivedSignal) receivedSignal = hasMicrophoneSignal(pcmWindow)
                        // The shared native VAD: accepting a window and reading its segments stay in one critical section.
                        val (segments, speechNow) = synchronized(vadLock) { segmenter.accept(pcmWindow) to segmenter.speech() }
                        send(segments)
                        if (speechNow != prevSpeechDetected) {
                            prevSpeechDetected = speechNow
                            withContext(Dispatchers.Main) { onSpeechActive(speechNow) }
                        }
                        if (pcmWindow.size < windowBytes) break
                    }
                } finally {
                    inputLevel = 0f
                    // The microphone is done; riding streams hear it now, not after recognition.
                    RecognitionSessionCoordinator.process.endPrimaryCapture(lease)
                    onRecordingDuration(capturedBytes * 1000L / (SAMPLE_RATE * 2))
                    if (!receivedSignal) onSilentCapture?.invoke()

                    try {
                        if (!discardOutput) {
                            val finalSegments = synchronized(vadLock) {
                                segmenter.finish {
                                    // At 100 ms, require stronger speech evidence to reject key clicks.
                                    createSessionVad(context, minSilenceSeconds, minSpeechSeconds = 0.1f, threshold = 0.7f)
                                }
                            }
                            send(finalSegments)
                        }
                    } finally {
                        segmentChannel.close()
                    }
                    if (prevSpeechDetected) {
                        withContext(Dispatchers.Main) { onSpeechActive(false) }
                    }
                    Log.i(TAG, "VAD reader stopped (${segmenter.emitted} segments emitted this session)")
                }
            }

            OfflineTranscriber.withModelSession {
                // Capture and pause detection already run while the recognizer loads.
                val transcriber = try {
                    transcriberProvider()
                } catch (e: Exception) {
                    Log.e(TAG, "Transcriber fetch failed: ${e.message}")
                    onRecognitionMetric(0, 0, false)
                    // Release the process-wide engine slot before any suspending
                    // cleanup. If the parent scope is already cancelled,
                    // cancelAndJoin() throws immediately and code after it would
                    // otherwise never run.
                    releaseRecognitionLease()
                    readerJob.cancel()
                    withContext(NonCancellable) {
                        input.close()
                        readerJob.join()
                        this@VadRecorder.microphone = null
                        withContext(Dispatchers.Main) { onDone(false) }
                        this@VadRecorder.isActive = false
                    }
                    return@launch
                }

                var textInserted = 0
                try {
                    for (segPcm in segmentChannel) {
                        val segMs = segPcm.size / 32
                        try {
                            val t0 = SystemClock.elapsedRealtime()
                            onRecognitionStarted()
                            val text = transcriber.transcribe(segPcm)
                            val dt = SystemClock.elapsedRealtime() - t0
                            onRecognitionMetric(segMs.toLong(), dt, true)
                            // Privacy: never write the recognised text to logcat
                            // (visible to anyone with adb access). See OfflineTranscriber
                            // for the same reasoning. Length only.
                            Log.i(TAG, "Transcribed ${segPcm.size}B (~${segMs}ms audio) in ${dt}ms → ${text.length} chars")
                            if (!discardOutput && text.isNotBlank()) {
                                withContext(Dispatchers.Main) { onSegment(text) }
                                textInserted++
                            }
                        } catch (e: Exception) {
                            onRecognitionMetric(segMs.toLong(), 0, false)
                            Log.e(TAG, "Segment transcription failed (${segMs}ms audio): ${e.message}")
                        }
                    }
                } finally {
                    // Release the lease before suspending, even on service cancellation.
                    releaseRecognitionLease()
                    readerJob.cancel()
                    withContext(NonCancellable) {
                        input.close()
                        readerJob.join()
                        this@VadRecorder.microphone = null
                        try {
                            withContext(Dispatchers.Main) {
                                onDone(!discardOutput && textInserted > 0)
                            }
                        } finally {
                            this@VadRecorder.isActive = false
                            stopRequested = false
                        }
                    }
                    // Keep sharedVad alive — it's reused across sessions.
                    Log.i(TAG, "VAD recording stopped")
                }
            }
        }
        job?.invokeOnCompletion {
            if (microphone === input && isActive) {
                releaseRecognitionLease()
                input.discard(scope)
                microphone = null
                isActive = false
            }
        }
    }

    /** Finish the microphone tail and drain its FIFO even when recognition is still loading. */
    fun stop() {
        if (!isActive || stopRequested) return
        stopRequested = true
        microphone?.finishAfterRelease()
        Log.i(TAG, "Stop requested — delivering captured audio")
    }

    /** The returned job completes after this capture has released the recognition engine. */
    fun cancel(): Job? {
        if (isActive) {
            discardOutput = true
            stopRequested = true
            microphone?.stop()
            job?.cancel()
            Log.i(TAG, "Cancel requested — captured audio and results will be discarded")
        }
        return job
    }

    private fun releaseRecognitionLease() {
        RecognitionSessionCoordinator.process.release(recognitionLease)
        recognitionLease = null
    }
}
