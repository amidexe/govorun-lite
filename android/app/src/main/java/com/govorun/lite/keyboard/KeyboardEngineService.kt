package com.govorun.lite.keyboard

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.govorun.lite.account.GovorunAccountRepository
import android.view.inputmethod.EditorInfo
import com.govorun.lite.service.VolumeDictationTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ru.govorun.keyboard.DictationInsertionKind
import ru.govorun.keyboard.DictationTrigger
import ru.govorun.keyboard.VoicePhase
import ru.govorun.keyboard.TextImprovementResult
import ru.govorun.keyboard.TextImprovementStatus

/** Owns the keyboard's voice pipeline in the same process as the floating bird and Recognition API. */
class KeyboardEngineService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val app get() = application as EmbeddedKeyboardApp
    private val edits = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val proofreader by lazy { KeyboardProofreader(this) }
    private var peer: Peer? = null
    private var volumeGesture = 0L

    override fun onCreate() {
        super.onCreate()
        app.keyboardEngine = this
        edits.launch {
            GovorunAccountRepository.state.map {
                Triple(
                    KeyboardSurfaceSettings.smartEditsAvailable(this@KeyboardEngineService),
                    KeyboardSurfaceSettings.editNeedsSubscription(this@KeyboardEngineService),
                    it.networkRefusal,
                )
            }
                .distinctUntilChanged().collect { publishSettings() }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onUnbind(intent: Intent): Boolean {
        peer?.let(::disconnect)
        return false
    }

    override fun onDestroy() {
        app.keyboardEngine = null
        peer?.let(::disconnect)
        edits.cancel()
        super.onDestroy()
    }

    internal fun publishSettings() {
        peer?.send { settings(KeyboardSurfaceSettings.read(this@KeyboardEngineService, includeEditStyles = true)) }
    }

    internal fun volumeTarget(): VolumeDictationTarget? {
        val current = peer?.takeIf { it.volumeAvailable } ?: return null
        val gesture = ++volumeGesture
        fun start(): (() -> Boolean)? {
            if (!current.send { volume(gesture, VOLUME_START) }) return null
            current.volumeRecording = gesture
            val previousRequest = current.request
            main.postDelayed({
                if (current.volumeRecording == gesture && current.request == previousRequest)
                    current.volumeRecording = null
            }, VOLUME_START_TIMEOUT_MS)
            return stop@{
                if (current.volumeRecording != gesture) return@stop false
                current.volumeRecording = null
                current.send { volume(gesture, VOLUME_STOP) }
            }
        }
        return VolumeDictationTarget(
            owner = current,
            prepare = { current.send { volume(gesture, VOLUME_PREPARE) } },
            discardPreparation = { current.send { volume(gesture, VOLUME_DISCARD) } },
            startHold = { start()?.let { stop -> { stop(); Unit } } },
            startHandsFree = ::start,
        )
    }

    private inner class Peer(val callback: IKeyboardClient) {
        val death = IBinder.DeathRecipient { main.post { disconnect(this) } }
        var volumeAvailable = false
        var volumeRecording: Long? = null
        var request = 0L
        var editRequest = 0L
        var editWork: Job? = null
        private var nextDelivery = 0L
        val deliveries = mutableMapOf<Long, CompletableDeferred<Boolean>>()
        val session = KeyboardDictationSession(
            this@KeyboardEngineService,
            app.keyboardStats,
            { phase, status, keep, canChangeStyle, stylingNotApplied ->
                if (phase != VoicePhase.CONNECTING && phase != VoicePhase.LISTENING) volumeRecording = null
                send { state(request, phase.ordinal, status, keep, canChangeStyle, stylingNotApplied) }
            },
            ::insert,
            speech = { active -> send { speech(request, active) } },
            level = { value, bluetooth -> send { recordingLevel(request, value, bluetooth) } },
            haptic = { kind -> send { dictationHaptic(request, kind.ordinal) } },
            notice = { message -> send { showNotice(request, message) } },
        )

        fun send(action: IKeyboardClient.() -> Unit): Boolean {
            if (peer !== this) return false
            return try {
                callback.action()
                true
            } catch (_: RemoteException) {
                main.post { disconnect(this) }
                false
            }
        }

        private suspend fun insert(editor: Long, text: String, kind: DictationInsertionKind, original: String?): Boolean {
            return acknowledge { delivery -> send { deliver(request, delivery, editor, text, kind.ordinal, original) } }
        }

        suspend fun improved(id: Long, result: TextImprovementResult): Boolean =
            if (result.status == TextImprovementStatus.OK || result.status == TextImprovementStatus.UNCHANGED) {
                acknowledge { delivery -> send { improved(id, delivery, result.status.ordinal, result.text) } }
            } else {
                send { improved(id, 0, result.status.ordinal, null) }
                false
            }

        private suspend fun acknowledge(sendResult: (Long) -> Boolean): Boolean {
            val delivery = ++nextDelivery
            val ack = CompletableDeferred<Boolean>()
            deliveries[delivery] = ack
            return try {
                sendResult(delivery) &&
                    withTimeoutOrNull(3_000) { ack.await() } == true
            } finally {
                deliveries.remove(delivery)
            }
        }
    }

    private fun disconnect(client: Peer) {
        if (peer !== client) return
        peer = null
        client.callback.asBinder().unlinkToDeath(client.death, 0)
        client.session.close()
        client.editWork?.cancel()
    }

    private fun onPeer(client: IKeyboardClient, orphan: () -> Unit = {}, action: Peer.() -> Unit) {
        main.post { peer?.takeIf { it.callback.asBinder() == client.asBinder() }?.action() ?: orphan() }
    }

    private val binder = object : IKeyboardEngine.Stub() {
        override fun attach(client: IKeyboardClient) {
            main.post {
                if (peer?.callback?.asBinder() != client.asBinder()) {
                    peer?.let(::disconnect)
                    val next = Peer(client)
                    try {
                        client.asBinder().linkToDeath(next.death, 0)
                    } catch (_: RemoteException) {
                        next.session.close()
                        return@post
                    }
                    peer = next
                }
                publishSettings()
            }
        }

        override fun detach(client: IKeyboardClient) = onPeer(client) { disconnect(this) }

        override fun setVolumeAvailable(client: IKeyboardClient, available: Boolean) =
            onPeer(client) { volumeAvailable = available }

        override fun prepare(client: IKeyboardClient, editor: Long, packageName: String, inputType: Int, imeOptions: Int) =
            onPeer(client) { session.prepare(editor, target(packageName, inputType, imeOptions)) }

        override fun discardPreparation(client: IKeyboardClient) = onPeer(client) { session.discardPreparation() }

        override fun start(client: IKeyboardClient, request: Long, editor: Long, packageName: String, inputType: Int,
            imeOptions: Int, fieldId: Int, fixture: ParcelFileDescriptor?, trigger: Int, style: String?) =
            onPeer(client, { fixture?.close() }) {
                val source = DictationTrigger.entries.getOrNull(trigger) ?: run {
                    fixture?.close()
                    return@onPeer
                }
                this.request = request
                session.start(editor, target(packageName, inputType, imeOptions, fieldId), fixture, source, style)
            }

        override fun stop(client: IKeyboardClient, request: Long, improve: Boolean) =
            onPeer(client) { if (this.request == request) session.stop(improve) }

        override fun setDictationStyle(client: IKeyboardClient, request: Long, style: String) =
            onPeer(client) { if (this.request == request) session.setStyle(style) }

        override fun cancel(client: IKeyboardClient, request: Long) =
            onPeer(client) { if (this.request == request) session.cancel() }

        override fun inserted(client: IKeyboardClient, delivery: Long, accepted: Boolean) =
            onPeer(client) { deliveries[delivery]?.complete(accepted) }

        override fun improve(client: IKeyboardClient, request: Long, packageName: String, inputType: Int,
                             imeOptions: Int, text: String, style: String?) = onPeer(client, orphan = {
            runCatching { client.improved(request, 0, TextImprovementStatus.UNAVAILABLE.ordinal, null) }
        }) {
            if (editWork?.isActive == true) {
                send { improved(request, 0, TextImprovementStatus.BUSY.ordinal, null) }
                return@onPeer
            }
            editRequest = request
            editWork = edits.launch {
                proofreader.improve(text, target(packageName, inputType, imeOptions), style) { result ->
                    // The IME allows a new edit once it receives this result. The old delivery
                    // has its own ID and can still await its receipt and report the outcome.
                    if (editRequest == request) editWork = null
                    improved(request, result)
                }
            }
        }

        override fun cancelImprovement(client: IKeyboardClient, request: Long) = onPeer(client) {
            if (editRequest == request) editWork?.cancel()
        }
    }

    private fun target(pkg: String, type: Int, options: Int, id: Int = 0) = EditorInfo().apply {
        packageName = pkg
        inputType = type
        imeOptions = options
        fieldId = id
    }

    internal companion object {
        private const val VOLUME_START_TIMEOUT_MS = 1_500L
        const val VOLUME_PREPARE = 0
        const val VOLUME_DISCARD = 1
        const val VOLUME_START = 2
        const val VOLUME_STOP = 3
    }
}
