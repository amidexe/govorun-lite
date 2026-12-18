package com.govorun.lite.transcriber

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/** One microphone and FIFO, handed from pointer admission to recognition. */
class MicrophoneCapture internal constructor(
    internal val capture: BufferedPcmCapture,
    internal val firstAcceptedPcm: Deferred<Unit>,
    private val reading: AtomicBoolean,
    private val stopDevice: () -> Unit,
    private val releaseDevice: () -> Unit,
    private val route: RecordingMicrophone? = null,
) {
    internal val indicator get() = route?.indicator
    internal val bluetoothInput get() = reading.get() && route?.bluetoothInput == true

    internal data class OpenedDevice(val record: AudioRecord, val alreadyOnPhone: Boolean)

    private val closed = AtomicBoolean(false)

    init {
        // End the physical route before the player regains focus, even if recognition is still draining the FIFO.
        capture.job.invokeOnCompletion {
            firstAcceptedPcm.cancel()
            releaseDevice()
        }
    }

    internal fun confirm(context: Context) {
        val focusGranted = DictationMediaPause.begin(context, capture.job)
        route?.start?.confirm(focusGranted)
    }

    // Five 32 ms PCM windows allow speech crossing the release event to reach AudioRecord.
    internal fun finishAfterRelease() {
        CoroutineScope(capture.job + Dispatchers.IO).launch {
            delay(160L)
            stop()
        }
    }

    internal fun stop() {
        if (!reading.getAndSet(false)) return
        if (route != null && !firstAcceptedPcm.isCompleted) capture.job.cancel()
        try { stopDevice() } catch (_: Exception) {}
    }
    internal suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        capture.job.cancel()
        withContext(NonCancellable) { capture.job.join(); capture.frames.cancel() }
    }
    internal fun discard(scope: CoroutineScope) {
        stop()
        capture.job.cancel()
        capture.frames.cancel()
        scope.launch(NonCancellable + Dispatchers.IO) { close() }
    }
    companion object {
        @SuppressLint("MissingPermission")
        internal fun open(context: Context, scope: CoroutineScope): MicrophoneCapture? {
            if (!scope.isActive) return null
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) return null
            val bytes = VadRecorder.VAD_WINDOW_SIZE * 2
            val reading = AtomicBoolean(true)
            val route = try { RecordingMicrophone(context, com.govorun.lite.util.MicrophonePrefs.mode(context)) }
                catch (_: RuntimeException) { return null }
            val reader = MicrophoneReader(
                open = { route.open(bytes) { !reading.get() || !scope.isActive } },
                accepts = route::accepts, fallback = route::recover,
                readDevice = { device, target, offset, count -> device.read(target, offset, count) },
                stopDevice = { it.stop() }, releaseDevice = { it.release() },
            )
            return MicrophoneCapture(BufferedPcmCapture(scope, bytes, reading::get, route::beforeCapture, reader::read),
                reader.firstAcceptedPcm, reading, reader::stop, { try { reader.close() } finally { route.close() } }, route)
        }

        @SuppressLint("MissingPermission")
        internal fun openDevice(bytes: Int, input: AudioDeviceInfo, route: MicrophoneRouting): OpenedDevice? {
            val minimum = AudioRecord.getMinBufferSize(VadRecorder.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return null
            val device = try {
                AudioRecord(MediaRecorder.AudioSource.MIC, VadRecorder.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    minimum.coerceAtLeast(bytes * 8))
            } catch (_: RuntimeException) { return null }
            try {
                val phone = input.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                val deferPhoneSelection = phone && !route.protectPlayback
                if (device.state == AudioRecord.STATE_INITIALIZED && route.allowInput(input.type) &&
                    (deferPhoneSelection || device.setPreferredDevice(input))) {
                    device.startRecording()
                    if (device.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        // Re-requesting the active phone input can recreate its recording track.
                        val alreadyOnPhone = phone && RecordingMicrophone.routedTo(device, input)
                        if (!deferPhoneSelection || alreadyOnPhone || device.setPreferredDevice(input)) {
                            return OpenedDevice(device, alreadyOnPhone)
                        }
                    }
                }
            } catch (_: RuntimeException) { /* Device disappeared or Android refused it. */ }
            device.release()
            return null
        }
    }
}

/** Main-thread gesture handoff; cancellation never creates a recognition job. */
class PendingMicrophoneCapture internal constructor(private val open: () -> MicrophoneCapture?) {
    constructor(context: Context, scope: CoroutineScope) : this({ MicrophoneCapture.open(context, scope) })
    private var pending: MicrophoneCapture? = null
    fun prepare() { if (pending == null) pending = open() }
    fun take(): MicrophoneCapture? = pending.also { pending = null }
    fun discard(scope: CoroutineScope) { take()?.discard(scope) }
}
