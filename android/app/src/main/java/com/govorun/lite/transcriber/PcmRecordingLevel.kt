package com.govorun.lite.transcriber

import kotlin.math.log10

/** Display level from a PCM16 window, with a noise floor and headroom for ordinary speech. */
internal fun pcmRecordingLevel(pcm: ByteArray): Float {
    val count = pcm.size / 2
    if (count == 0) return 0f
    var squares = 0L
    for (i in 1 until pcm.size step 2) {
        val sample = (pcm[i].toInt() shl 8) or (pcm[i - 1].toInt() and 0xff)
        squares += sample * sample
    }
    if (squares == 0L) return 0f
    val db = 10.0 * log10(squares / (count * 32768.0 * 32768.0))
    return ((db + 48.0) / 34.0).coerceIn(0.0, 1.0).toFloat()
}
