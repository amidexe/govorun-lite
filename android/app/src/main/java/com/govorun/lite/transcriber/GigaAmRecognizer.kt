package com.govorun.lite.transcriber

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.govorun.lite.model.GigaAmModel
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer

/** GigaAM v4 offline RNN-T. Both graphs use the same CPU runtime as Silero VAD. */
internal class GigaAmRecognizer private constructor(
    private val environment: OrtEnvironment,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val pieces: List<String>,
) : Closeable {
    companion object {
        fun open(directory: File, decoderFile: String = GigaAmModel.DECODER, threads: Int = 4): GigaAmRecognizer {
            val pieces = File(directory, GigaAmModel.TOKENS).readLines()
            require(pieces.size == 1024) { "Invalid GigaAM vocabulary" }
            val environment = OrtEnvironment.getEnvironment()
            fun openGraph(fileName: String, keepWorkersReady: Boolean): OrtSession =
                OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(threads)
                    options.setInterOpNumThreads(1)
                    options.addConfigEntry("session.intra_op.allow_spinning", if (keepWorkersReady) "1" else "0")
                    if (keepWorkersReady) {
                        // Stop active waiting as soon as the encoder returns.
                        options.addConfigEntry("session.force_spinning_stop", "1")
                    }
                    environment.createSession(File(directory, fileName).path, options)
                }

            val encoder = openGraph(GigaAmModel.ENCODER, keepWorkersReady = true)
            try {
                val decoder = openGraph(decoderFile, keepWorkersReady = false)
                return GigaAmRecognizer(environment, encoder, decoder, pieces)
            } catch (failure: Throwable) {
                encoder.close()
                throw failure
            }
        }
    }

    fun decode(samples: FloatArray, withWords: Boolean): TimedTranscript {
        // The uncentered analysis window needs at least 20 ms of sound.
        if (samples.size < 320) return TimedTranscript("", emptyList())
        val shape = longArrayOf(1, 1, samples.size.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), shape).use { waveform ->
            encoder.run(mapOf("pcm" to waveform)).use { encoded ->
                val frameCount = encoded.get("encoded_len").get() as OnnxTensor
                val inputs = mapOf("projected" to encoded.get("head_outputs").get() as OnnxTensor, "lengths" to frameCount)
                decoder.run(inputs).use { result ->
                    val ids = (result.get("tokens").get() as OnnxTensor).longBuffer
                    val tokens = Array(ids.remaining()) { pieces[ids.get().toInt()] }
                    val text = tokens.joinToString("").replace('▁', ' ').trim()
                    if (!withWords || tokens.isEmpty()) return TimedTranscript(text, emptyList())
                    val frames = (result.get("frames").get() as OnnxTensor).longBuffer
                    check(frames.remaining() == tokens.size)
                    val secondsPerFrame = samples.size / (16_000f * frameCount.longBuffer.get())
                    val timestamps = FloatArray(tokens.size) { frames.get() * secondsPerFrame }
                    return TimedTranscript(text, WordTimestamps.fromTokens(tokens, timestamps, samples.size / 16L))
                }
            }
        }
    }

    override fun close() {
        try {
            decoder.close()
        } finally {
            encoder.close()
        }
    }
}
