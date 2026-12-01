package com.govorun.lite.api

import android.content.Context
import com.govorun.lite.transcriber.VadRecorder
import com.k2fsa.sherpa.onnx.Vad
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Optional file admission. Keeps whole original passes and their original sample offsets.
 * One pass of lookahead supplies source context even when input is a pipe. Memory is bounded.
 * Detector failure retains all remaining audio; input, decoding and cancellation failures propagate.
 */
internal object FileSpeechPasses {
    const val CONTEXT_BYTES = 16_000 * 2

    interface Detector : AutoCloseable {
        suspend fun admits(context: ByteArray): Boolean
    }

    suspend fun read(
        input: InputStream,
        create: () -> Detector,
        beforeBlock: suspend () -> Unit = {},
        emit: suspend (ByteArray, Long) -> Unit,
    ) {
        var detector = try { create() } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
        var pending: ByteArray? = null
        var pendingStart = 0L
        var before = ByteArray(0)
        suspend fun flush(after: ByteArray) {
            val pcm = pending ?: return
            currentCoroutineContext().ensureActive()
            beforeBlock()
            val keep = try {
                detector?.admits(context(before, pcm, after)) ?: true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                runCatching { detector?.close() }
                detector = null
                true
            }
            if (keep) emit(pcm, pendingStart)
            before = pcm.takeLastBytes(CONTEXT_BYTES)
        }
        try {
            FilePcmPasses.read(input) { pcm, start ->
                flush(pcm)
                pending = pcm
                pendingStart = start
            }
            flush(ByteArray(0))
        } finally { runCatching { detector?.close() } }
    }

    fun context(before: ByteArray, pcm: ByteArray, after: ByteArray): ByteArray {
        require(before.size % 2 == 0 && pcm.size % 2 == 0 && after.size % 2 == 0)
        val result = ByteArray(pcm.size + 2 * CONTEXT_BYTES)
        val left = minOf(before.size, CONTEXT_BYTES)
        before.copyInto(result, CONTEXT_BYTES - left, before.size - left)
        pcm.copyInto(result, CONTEXT_BYTES)
        after.copyInto(result, CONTEXT_BYTES + pcm.size, 0, minOf(after.size, CONTEXT_BYTES))
        return result
    }

    private fun ByteArray.takeLastBytes(count: Int) = copyOfRange(maxOf(0, size - count), size)
}

/** Reuses the bundled microphone model; normalization affects only the detector copy. */
internal class FileSpeechDetector(private val vad: Vad) : FileSpeechPasses.Detector {
    override suspend fun admits(context: ByteArray): Boolean {
        var peak = 0
        for (i in context.indices step 2) peak = maxOf(peak, kotlin.math.abs(sample(context, i)))
        val gain = if (peak == 0) 1f else maxOf(1f, 8192f / peak)
        vad.reset()
        var at = 0
        while (at < context.size) {
            currentCoroutineContext().ensureActive()
            vad.acceptWaveform(FloatArray(512) {
                val i = at + it * 2
                if (i + 1 < context.size) sample(context, i) * gain / 32768f else 0f
            })
            if (vad.isSpeechDetected()) return true
            at += 1024
        }
        return false
    }
    override fun close() = vad.release()
    companion object {
        private fun sample(pcm: ByteArray, at: Int) =
            ((pcm[at].toInt() and 255) or (pcm[at + 1].toInt() shl 8)).toShort().toInt()
        fun create(context: Context) = FileSpeechDetector(VadRecorder.createSessionVad(
            context, minSilenceSeconds = 0.1f, minSpeechSeconds = 0.001f, threshold = 0.3f))
    }
}
