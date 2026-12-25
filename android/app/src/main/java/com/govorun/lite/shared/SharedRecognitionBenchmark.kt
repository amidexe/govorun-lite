package com.govorun.lite.shared

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal object SharedRecognitionBenchmark {
    data class Fixture(val name: String, val sha256: String, val segments: IntArray) {
        fun prepare(wav: ByteArray): List<FloatArray> {
            check(wav.size == 44 + 2 * segments.sum())
            val digest = MessageDigest.getInstance("SHA-256").digest(wav)
            check(digest.joinToString("") { "%02x".format(it) } == sha256)
            val pcm = ByteBuffer.wrap(wav, 44, wav.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return segments.map { size -> FloatArray(size) { pcm.get().toFloat() / 32768f } }
        }
    }

    data class Protocol(val method: String, val passes: Int, val short: Fixture, val long: Fixture)
    data class Result(val shortMs: Double, val longMs: Double, val factor: Double)

    val protocol: Protocol by lazy {
        SharedBusiness.requireAvailable()
        val spec = JSONObject(protocolNative())
        Protocol(spec.getString("method"), spec.getInt("passes"),
            fixture(spec.getJSONObject("short")), fixture(spec.getJSONObject("long")))
    }

    fun summarize(short: DoubleArray, long: DoubleArray): Result {
        val values = checkNotNull(summarizeNative(short, long))
        check(values[2].isFinite() && values[2] > 0.0)
        return Result(values[0], values[1], values[2])
    }

    private fun fixture(spec: JSONObject): Fixture {
        val segments = spec.getJSONArray("segments")
        return Fixture(spec.getString("name"), spec.getString("sha256"),
            IntArray(segments.length()) { segments.getInt(it) })
    }

    private external fun protocolNative(): String
    private external fun summarizeNative(short: DoubleArray, long: DoubleArray): DoubleArray?
}
