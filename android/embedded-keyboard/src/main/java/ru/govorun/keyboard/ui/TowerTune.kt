// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import kotlin.math.PI
import kotlin.math.sin

/** Small original pentatonic score. Render one block at a time, never an audio asset. */
internal class TowerTune {
    companion object {
        const val RATE = 24000
        const val BLOCK = 480
        private const val HALF_BEAT = 7200
        private const val MASK = 1023
        private val wave = FloatArray(MASK + 1) { sin(2 * PI * it / (MASK + 1)).toFloat() }
        private val bass = intArrayOf(147, 110, 123, 98)
        private val melody = intArrayOf(
            440, 0, 494, 587, 0, 494, 0, 0,
            370, 0, 330, 0, 440, 0, 0, 0,
            294, 0, 370, 440, 0, 494, 0, 0,
            392, 0, 370, 0, 330, 0, 294, 0,
        )
        private val tones = intArrayOf(523, 587, 659, 784)
    }

    private class Note {
        private var phase = 0
        private var increment = 0
        private var level = 0f
        private var release = 0f
        private var age = 0
        fun strike(hz: Int, gain: Float, fade: Float) {
            increment = ((hz.toLong() shl 26) / RATE).toInt()
            level = gain
            release = fade
            phase = 0
            age = 0
        }
        fun silence() { level = 0f }
        fun sample(): Float {
            if (level < .35f) return 0f
            val pos = phase ushr 16
            phase = (phase + increment) and 0x3ffffff
            val amp = if (age < 155) level * age++ / 155f else level
            level *= release
            return amp * (wave[pos] + .16f*wave[(2*pos) and MASK])
        }
    }

    private val lead = Note()
    private val low = Note()
    private val ping = Note()
    private val overtone = Note()
    private var beat = 0
    private var remaining = 0
    private var bell = 0
    private var echo = -1
    val ringing get() = bell > 0

    /** A quiet pluck, shorter and softer than the cue for a landing. */
    fun letter(letter: Int) {
        overtone.silence()
        ping.strike(tones[(letter-1)%4],1430f,.9968f)
        echo=-1
        knock=0
        bell=RATE/10
    }

    // A block hitting wood excites a low mode and two shorter, inharmonic
    // modes. A miss bounces once, a milestone resolves into a pitched note.
    private val body = Note()
    private val edge = Note()
    private var knock = 0
    private var chipped = false
    fun cue(chain: Int) {
        overtone.silence()
        chipped = chain == 0
        val pitch=if (chipped) 125 else 173+((chain-1)%4)*8
        body.strike(pitch,3820f,.99866f)
        edge.strike(pitch*13/5,2130f,.99757f)
        ping.strike(pitch*37/5,1910f,.9925f)
        knock=RATE/4
        echo=when {
            chipped -> RATE/12
            chain%4==0 -> RATE/16
            else -> -1
        }
        bell=if(echo<0) knock else RATE
    }

    fun render(out: ShortArray, music: Boolean) {
        for(i in out.indices) {
            var v=0f
            if (music) {
                if (remaining == 0) {
                    if (beat%4==0) low.strike(bass[beat/8], 1510f,.99975f)
                    if (melody[beat]>0) lead.strike(melody[beat], 1090f, .99965f)
                    beat = (beat+1)%melody.size
                    remaining=HALF_BEAT
                }
                remaining--
                v=low.sample()+lead.sample()
            }
            if (bell>0) {
                if (echo==0) {
                    if (chipped) edge.strike(285,1590f,.9973f)
                    else overtone.strike(784,1860f,.99941f)
                }
                if (knock>0) {
                    v+=body.sample()+edge.sample()
                    knock--
                }
                echo--
                bell--
                v+=ping.sample()+overtone.sample()
            }
            out[i]=v.toInt().toShort()
        }
    }
}
