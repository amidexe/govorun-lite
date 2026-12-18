package com.govorun.lite.transcriber

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.govorun.lite.model.settings.MicrophoneMode

/** Owns only this recording's preference/request. Never changes mode, volume or audio focus. */
internal class RecordingMicrophone(context: Context, mode: MicrophoneMode) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val routing = MicrophoneRouting(mode, { DictationMediaPause.bluetoothOutput(audio) }) {
        DictationMediaPause.playbackActive(audio)
    }
    private data class Candidate(val device: MicrophoneDevice, val input: AudioDeviceInfo?, val communication: AudioDeviceInfo? = null)
    private val communication = MicrophoneCommunication<AudioDeviceInfo>(
        { runCatching { audio.setCommunicationDevice(it) }.getOrDefault(false) },
        { runCatching { audio.clearCommunicationDevice() }; Unit },
    )
    val indicator = MicrophoneIndicator()
    @Volatile private var available = enumerate()
    private val choice = MicrophoneChoice(routing.headset, available.map { it.device })
    @Volatile private var target = choice.current(available.map { it.device })
    val start = MicrophoneStart(target)
    suspend fun beforeCapture() = start.beforeCapture(routing)

    private var active: Candidate? = null
    @Volatile private var revision = 0
    private var activeRevision = 0
    @Volatile var bluetoothInput = false
        private set
    @Volatile private var closed = false
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh(added)
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            synchronized(this@RecordingMicrophone) {
                // A SCO source can disappear before its sink. Invalidate that recorder/request too.
                if (removed.any { it.id == active?.input?.id || it.id == target?.id }) {
                    revision++
                    communication.close()
                    target?.let(choice::retry)
                }
                refresh()
            }
        }
    }
    private val modes = AudioManager.OnModeChangedListener { refresh() }
    private val routes = AudioManager.OnCommunicationDeviceChangedListener { device ->
        synchronized(this) {
            if (closed || device?.id != audio.communicationDevice?.id) return@OnCommunicationDeviceChangedListener
            // Only an external recovered route re-arms a refused device. Our own set/clear callbacks must not loop.
            if (!communication.owned && device != null && audio.communicationDevice?.id == device.id) {
                choice.retry(MicrophoneDevice(device.id, device.type))
            }
            val sink = available.firstOrNull { it.device == target }?.communication
            if (sink != null && device?.id != sink.id) revision++
            refresh()
        }
    }

    init {
        audio.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
        audio.addOnModeChangedListener(context.mainExecutor, modes)
        audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, routes)
    }

    private fun enumerate(): List<Candidate> {
        val devices = audio.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS)
        if (devices.any { MicrophoneIndicator.external(it.type) }) indicator.connected()
        val inputs = devices.filter { it.isSource }
        val mode = audio.mode
        val direct = inputs.filter { routing.directInput(it.type, mode) }
            .map { Candidate(MicrophoneDevice(it.id, it.type), it) }
        if (mode != AudioManager.MODE_NORMAL || !routing.headset || routing.protectPlayback) return direct
        // LE Audio exposes a real recording device. Prefer it to switching the whole communication route.
        return direct + audio.availableCommunicationDevices.mapNotNull { sink ->
            val input = inputs.firstOrNull { matches(it, sink) }
            if (routing.communication(sink.type, input != null, communication.device?.id == sink.id))
                Candidate(MicrophoneDevice(sink.id, sink.type), input, sink)
            else null
        }
    }

    @Synchronized private fun refresh(added: Array<out AudioDeviceInfo> = emptyArray()) {
        if (closed) return
        available = enumerate()
        if (!communication.owned) available.filter { candidate ->
            candidate.communication?.let { sink -> added.any { matches(it, sink) } } == true
        }.forEach { choice.retry(it.device) }
        val next = choice.current(available.map { it.device })
        if (target != next || revision != activeRevision) bluetoothInput = false
        if (target != next || audio.mode != AudioManager.MODE_NORMAL) communication.close()
        target = next
    }

    @Synchronized private fun fallback() {
        communication.close()
        target = choice.fallback(available.map { it.device })
    }

    /** A planned handoff is not a route failure and must not blacklist the newly connected headset. */
    @Synchronized fun recover() {
        bluetoothInput = false
        if (!closed && revision == activeRevision) {
            val next = choice.recover(active?.device, available.map { it.device })
            if (target != next) communication.close()
            target = next
        }
    }

    /** Capture worker only. Bounded waits; a refused device is retried on connection/route recovery. */
    fun open(bufferBytes: Int, cancelled: () -> Boolean): AudioRecord? {
        var attempts = 0
        while (!closed && !cancelled()) {
            val candidate = synchronized(this) { refresh(); available.firstOrNull { it.device == target } } ?: return null
            val selected = candidate.device
            if (!selected.phone && attempts++ >= 2) {
                synchronized(this) { if (target == selected) fallback() }; continue
            }
            val version = synchronized(this) { revision }
            fun waiting(ms: Long, ready: () -> Boolean): Boolean {
                val deadline = SystemClock.elapsedRealtime() + ms
                while (!closed && !cancelled() && target == selected && version == revision) {
                    if (ready()) return true
                    if (SystemClock.elapsedRealtime() >= deadline) break
                    Thread.sleep(25)
                }
                return false
            }
            var input = candidate.input
            val sink = candidate.communication
            val requested = sink == null || synchronized(this) {
                !closed && !cancelled() && target == selected && version == revision &&
                    audio.mode == AudioManager.MODE_NORMAL && routing.allowInput(sink.type) && communication.request(sink)
            }
            val connected = requested && (sink == null || waiting(5_000) {
                input = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { matches(it, sink) }
                audio.communicationDevice?.id == sink.id && input != null
            })
            val opened = if (connected && !closed && !cancelled() && target == selected && revision == version)
                input?.let { MicrophoneCapture.openDevice(bufferBytes, it, routing) } else null
            val record = opened?.record
            var preserveStartup = opened?.alreadyOnPhone == true
            if (record != null && waiting(1_500) {
                    routedTo(record, input!!).also { if (!it) preserveStartup = false }
                }) {
                if (!preserveStartup) {
                    // A route change can leave samples from the previous input in the buffer.
                    val discard = ByteArray(bufferBytes)
                    var remaining = bufferBytes * 8
                    while (remaining > 0) {
                        val read = record.read(discard, 0, minOf(discard.size, remaining), AudioRecord.READ_NON_BLOCKING)
                        if (read <= 0) break
                        remaining -= read
                    }
                }
                synchronized(this) { active = candidate.copy(input = input); activeRevision = version }
                return record
            }
            record?.let { runCatching { it.stop() }; it.release() }
            if (closed || cancelled()) return null
            synchronized(this) {
                if (target == selected && revision == version) {
                    if (selected.phone) return null
                    fallback()
                }
            }
        }
        return null
    }

    /** A submitted communication request is not proof of the actual AudioRecord input. */
    @Synchronized fun accepts(record: AudioRecord): Boolean {
        val current = active
        val input = current?.input
        val accepted = !closed && input != null && target == current.device &&
            revision == activeRevision && routedTo(record, input)
        // Only a successful PCM read on the verified input can light the badge.
        bluetoothInput = accepted && isBluetoothMicrophone(input?.type)
        if (accepted) indicator.verified(current.device) { input.productName }
        return accepted
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        indicator.close()
        bluetoothInput = false
        communication.close()
        audio.unregisterAudioDeviceCallback(devices)
        audio.removeOnModeChangedListener(modes)
        audio.removeOnCommunicationDeviceChangedListener(routes)
    }

    companion object {
        private fun matches(input: AudioDeviceInfo, output: AudioDeviceInfo): Boolean =
            input.type == output.type && (input.address == output.address || input.address.isEmpty() || output.address.isEmpty())
        internal fun routedTo(record: AudioRecord, input: AudioDeviceInfo): Boolean =
            runCatching { record.routedDevice?.let { it.id == input.id || (input.type == AudioDeviceInfo.TYPE_BUILTIN_MIC && it.type == input.type) } == true }.getOrDefault(false)
    }
}
