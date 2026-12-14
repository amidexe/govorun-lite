package com.govorun.lite.transcriber

import android.content.Context
import android.util.Log
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.util.ModelUnloadPrefs
import com.govorun.lite.util.RecognitionVariantPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Offline ASR using GigaAM v4 E2E RNN-T on ONNX Runtime.
 * Shares a single CPU recognizer across all dictation entry points in this process.
 */
class OfflineTranscriber private constructor(
    private val context: Context,
    private val diagnosticRecognizer: GigaAmRecognizer? = null,
) : Transcriber {
    val activeProvider get() = provider
    private var diagnosticClosed = false

    companion object {
        private const val TAG = "OfflineTranscriber"
        private val provider = "cpu"
        private val retentionLock = Any()
        private val modelLock = Any()
        private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var idleRelease: Job? = null
        @Volatile private var recognizer: GigaAmRecognizer? = null
        private var loadedVariant: String? = null
        private var unloadMinutes = 0
        private var activeSessions = 0

        suspend fun getInstance(
            context: Context,
            onReady: (Long, Boolean) -> Unit = { _, _ -> },
        ): OfflineTranscriber = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            useRecognizer(app, onReady) {}
            OfflineTranscriber(app)
        }

        // Called on the benchmark worker. Do not transfer a newly allocated native
        // resource across a cancellable dispatcher boundary before the caller owns it.
        internal fun createDiagnostic(context: Context): OfflineTranscriber =
            OfflineTranscriber(context.applicationContext, buildRecognizer(context))

        // Session owners enter on an IO worker. Retention alone never loads a model.
        internal inline fun <T> withModelSession(block: () -> T): T {
            synchronized(retentionLock) {
                activeSessions++
                idleRelease?.cancel()
                idleRelease = null
            }
            try {
                return block()
            } finally {
                synchronized(retentionLock) {
                    activeSessions--
                    scheduleIdleRelease()
                }
            }
        }

        internal fun setModelUnloadMinutes(context: Context, minutes: Int) = synchronized(retentionLock) {
            ModelUnloadPrefs.write(context, minutes)
            unloadMinutes = minutes
            scheduleIdleRelease()
        }

        private fun <T> useRecognizer(
            context: Context,
            onReady: (Long, Boolean) -> Unit = { _, _ -> },
            use: (GigaAmRecognizer) -> T,
        ): T = synchronized(modelLock) {
            val wanted = RecognitionVariantPrefs.active(context)
            val loaded = recognizer
            if (loaded != null && loadedVariant != wanted) {
                synchronized(retentionLock) {
                    recognizer = null
                    loadedVariant = null
                }
                loaded.close()
            }
            val current = recognizer
            val start = android.os.SystemClock.elapsedRealtime()
            val model = current ?: GigaAmRecognizer.open(
                GigaAmModel.modelDir(context),
                decoderFileFor(wanted),
            ).also {
                synchronized(retentionLock) {
                    unloadMinutes = ModelUnloadPrefs.read(context)
                    loadedVariant = wanted
                    recognizer = it
                }
            }
            try {
                onReady(if (current == null) android.os.SystemClock.elapsedRealtime() - start else 0, current != null)
                use(model)
            } finally {
                synchronized(retentionLock) { scheduleIdleRelease() }
            }
        }

        // Called under retentionLock. Only the IO worker takes both locks, always modelLock first.
        private fun scheduleIdleRelease() {
            idleRelease?.cancel()
            idleRelease = null
            if (activeSessions != 0 || recognizer == null || unloadMinutes == 0) return
            val idleMillis = unloadMinutes * 60_000L
            idleRelease = idleScope.launch {
                delay(idleMillis)
                synchronized(modelLock) {
                    val expired = synchronized(retentionLock) {
                        ensureActive()
                        idleRelease = null
                        loadedVariant = null
                        recognizer.also { recognizer = null }
                    }
                    expired?.close()
                    Log.i(TAG, "GigaAM session released after idle")
                }
            }
        }

        private fun decoderFileFor(variant: String): String =
            if (variant == RecognitionVariantPrefs.DEV) GigaAmModel.DECODER_DEV else GigaAmModel.DECODER

        private fun buildRecognizer(context: Context): GigaAmRecognizer {
            val variant = RecognitionVariantPrefs.active(context)
            return GigaAmRecognizer.open(GigaAmModel.modelDir(context), decoderFileFor(variant))
        }
    }

    internal fun closeDiagnostic() {
        synchronized(this) {
            if (!diagnosticClosed) {
                diagnosticClosed = true
                diagnosticRecognizer?.close()
            }
        }
    }

    override suspend fun transcribe(
        pcmData: ByteArray,
        rate: Int,
        width: Int,
        channels: Int,
    ): String = decode(pcmData, withWords = false).text

    override suspend fun transcribeTimed(
        pcmData: ByteArray,
        rate: Int,
        width: Int,
        channels: Int,
    ): TimedTranscript = decode(pcmData, withWords = true)

    private suspend fun decode(
        pcmData: ByteArray,
        withWords: Boolean,
    ): TimedTranscript = withContext(Dispatchers.Default) {
        if (pcmData.isEmpty()) return@withContext TimedTranscript("", emptyList())

        val buf = ByteBuffer.wrap(pcmData).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = FloatArray(buf.remaining()) { buf.get().toFloat() / 32768f }

        val diagnostic = diagnosticRecognizer
        val transcript = if (diagnostic == null) {
            useRecognizer(context) { it.decode(samples, withWords) }
        } else synchronized(this@OfflineTranscriber) {
            check(!diagnosticClosed)
            diagnostic.decode(samples, withWords)
        }
        val text = transcript.text

        // Privacy: log only the length, never the recognised text content.
        // logcat is visible to anyone who runs `adb logcat` while the app is
        // active and persists in the system ring buffer; even though it's
        // volatile, leaking the user's dictated text there violates the
        // "nothing leaves the device" promise that's the project's main USP.
        Log.i(TAG, "Offline transcript: ${text.length} chars")
        transcript
    }
}
