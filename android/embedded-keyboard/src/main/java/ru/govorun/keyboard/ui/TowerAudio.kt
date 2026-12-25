// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.*
import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Exists only during play while game sound is enabled. No recordings, external player or audio files. */
internal class TowerAudio(private val context: Context, private val music: Boolean) : AutoCloseable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val cues = ArrayBlockingQueue<Int>(3)
    private val playing = AtomicBoolean()
    private var focus: AudioFocusRequest? = null
    private var worker: Thread? = null
    private var registered = false
    private val disconnect = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onMute()
        }
    }
    private var onMute: () -> Unit = {}

    fun start(mute: () -> Unit) {
        onMute = mute
        try {
            val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { change ->
                    if (change<0 && playing.get()) mute()
                }.build()
            if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                mute()
                return
            }
            focus=request
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT>=33) context.registerReceiver(disconnect,filter,Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(disconnect,filter)
            registered=true
            playing.set(true)
            worker=Thread({
                try { pump() }
                catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                catch (_: RuntimeException) {
                    context.mainExecutor.execute { if (playing.get()) mute() }
                }
            }, "typing-game-audio").apply { start() }
        } catch (_: RuntimeException) {
            close()
            mute()
        }
    }

    private fun pump() {
        val tune=TowerTune()
        val block=ShortArray(TowerTune.BLOCK)
        val min=AudioTrack.getMinBufferSize(TowerTune.RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
        val track=AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(TowerTune.RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, 4*TowerTune.BLOCK)).setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            if(!playing.get()) return
            track.play()
            while(playing.get()) {
                val cue=if (!music && !tune.ringing) cues.take() else cues.poll()
                if(cue!=null) {
                    if (cue<0) tune.letter(-cue) else tune.cue(cue)
                }
                tune.render(block,music)
                var n=0
                while (n<block.size && playing.get()) {
                    val count = track.write(block,n,block.size-n,AudioTrack.WRITE_BLOCKING)
                    check(count>0)
                    n+=count
                }
            }
        } finally {
            try {
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                }
            } finally { track.release() }
        }
    }

    // Negative queue entries are short letter ticks, positive entries finish a word.
    fun letter(letter: Int) { if (playing.get()) cues.offer(-letter) }
    fun cue(chain: Int) { if (playing.get()) cues.offer(chain) }

    override fun close() {
        playing.set(false)
        worker?.interrupt()
        worker=null
        if(registered) {
            context.unregisterReceiver(disconnect)
            registered=false
        }
        focus?.let { manager.abandonAudioFocusRequest(it) }
        focus=null
        onMute={}
    }
}

@Composable
internal fun towerPlayer(active: Boolean, music: Boolean, mute: () -> Unit): TowerAudio? {
    val context=LocalContext.current.applicationContext
    val muted by rememberUpdatedState(mute)
    val player=remember(active,music,context) { if(active) TowerAudio(context,music) else null }
    DisposableEffect(player) {
        player?.start { muted() }
        onDispose { player?.close() }
    }
    return player
}
