package com.govorun.lite.keyboard

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import ru.govorun.keyboard.TextImprovementResult
import ru.govorun.keyboard.TextImprovementStatus
import com.govorun.lite.service.InputFieldFilter
import com.govorun.lite.service.RecordingScreenAwakeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import ru.govorun.keyboard.DictationInsertionKind
import ru.govorun.keyboard.DICTATION_STYLE_OFF
import ru.govorun.keyboard.DictationTrigger
import ru.govorun.keyboard.KeyboardEditStyle
import ru.govorun.keyboard.isKeyboardToolTextField
import ru.govorun.keyboard.EmbeddedVoice
import ru.govorun.keyboard.KeyboardDictationHaptic
import ru.govorun.keyboard.KeyboardVoiceEditor
import ru.govorun.keyboard.PreparedVolumeHold
import ru.govorun.keyboard.VoicePhase
import ru.govorun.keyboard.performKeyboardDictationHaptic

/** UI and editor stay local. Nothing on the IME thread waits for the engine process. */
internal class RemoteKeyboardVoice(
    private val ime: InputMethodService,
    private val voiceEditor: KeyboardVoiceEditor,
    private val render: (String, Boolean) -> Unit,
    private val insert: (Long, String, DictationInsertionKind) -> Boolean,
    private val settings: (KeyboardSurfaceSettings) -> Unit,
) : EmbeddedVoice {
    private val main = Handler(Looper.getMainLooper())
    private val fixtureWriter = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val screenAwake = RecordingScreenAwakeController(ime)
    private val activeEngine = ActiveKeyboardEngineBinding(ime)
    private var visible = false
    private var keepScreenOn = false
    private var connection: Connection? = null
    private var ready = false
    private var remote: IKeyboardEngine? = null
    private var volumeAvailable = false
    private var preparation: Pair<Long, EditorInfo>? = null
    private var pendingStart: (() -> Unit)? = null
    private var stopOnConnect: Boolean? = null
    private var retainFailedDictation = true
    private var nextRequest = 0L
    private var request = 0L
    private var improvement: Improvement? = null
    private var volume: VolumeGesture? = null
    private var message = "Готово"
    private var dictationSettings: KeyboardSurfaceSettings? = null
    private var captureStyle: CaptureStyle? = null

    private class CaptureStyle(val trigger: DictationTrigger, val app: String, val editor: Long, var requestedStyle: String? = null) {
        var canChange = false
    }

    override val displayedDictationStyling: Boolean?
        get() {
            val snapshot = dictationSettings ?: return null
            val info = ime.currentInputEditorInfo?.takeIf(::isKeyboardToolTextField) ?: return null
            val capture = captureStyle
            if (capture != null && capture.app != info.packageName) return null
            if (snapshot.dictationStyleBlock != null || !snapshot.smartEditsAvailable) return false
            val style = capture?.requestedStyle
            return style?.let { it != DICTATION_STYLE_OFF } ?: snapshot.automaticStyle(ime, info, capture?.trigger ?: DictationTrigger.TAP)
        }
    override val dictationStylingEnabled: Boolean?
        get() = if (captureStyle == null || captureStyle?.canChange == true &&
            (phase == VoicePhase.CONNECTING || phase == VoicePhase.LISTENING)) displayedDictationStyling else null

    override val dictationStyleName: String?
        get() {
            val info = ime.currentInputEditorInfo ?: return null
            if (!isKeyboardToolTextField(info)) return null
            return dictationSettings?.defaultDictationStyleName
        }

    override val dictationStyleBlock get() = dictationSettings?.dictationStyleBlock

    override fun toggleDictationStyling(): Boolean = false

    override var phase = VoicePhase.READY
        private set
    override val active get() = request != 0L
    override val capturing get() = phase == VoicePhase.LISTENING
    override var bluetoothInput = false
        private set

    private val startTimeout = Runnable {
        if (phase == VoicePhase.CONNECTING) abort("Не удалось запустить диктовку")
    }

    private class VolumeGesture(val id: Long, val target: PreparedVolumeHold) {
        var stop: (() -> Unit)? = null
    }

    private data class Improvement(val id: Long, val complete: (TextImprovementResult) -> Boolean)

    private inner class Connection : ServiceConnection {
        private fun received(action: () -> Unit) {
            main.post { if (connection === this && remote != null) action() }
        }

        val client = object : IKeyboardClient.Stub() {
            override fun settings(data: Bundle) = received {
                val snapshot = KeyboardSurfaceSettings.decode(data)
                val firstSnapshot = !ready
                dictationSettings = snapshot
                ready = true
                settings(snapshot)
                if (firstSnapshot) {
                    send { setVolumeAvailable(it, volumeAvailable) }
                    preparation?.let { (editor, info) -> sendPrepare(editor, info) }
                    pendingStart?.also { pendingStart = null }?.invoke()
                    stopOnConnect?.let { improve -> send { stop(it, request, improve) } }
                }
            }

            override fun state(id: Long, state: Int, status: String, awake: Boolean, canChangeStyle: Boolean,
                               stylingNotApplied: Boolean) = received {
                if (id == 0L || id != request) return@received
                val next = VoicePhase.entries[state]
                main.removeCallbacks(startTimeout)
                val styleCapabilityChanged = captureStyle?.canChange != canChangeStyle
                captureStyle?.canChange = canChangeStyle
                if (next == VoicePhase.READY || next == VoicePhase.ERROR) clearRequest()
                show(next, status, awake, styleCapabilityChanged)
                if (stylingNotApplied) voiceEditor.signalDictationStylingFailure()
                releaseIfIdle()
            }

            override fun deliver(id: Long, delivery: Long, editor: Long, text: String, insertionKind: Int, original: String?) = received {
                val kind = DictationInsertionKind.entries.getOrNull(insertionKind)
                val accepted = request == id && kind != null && ru.govorun.keyboard.RecoveryText.insertForField(retainFailedDictation) {
                    insert(editor, text, kind)
                }
                if (accepted && original != null) voiceEditor.rememberDeliveredEdit(editor, text, original)
                send { inserted(it, delivery, accepted) }
            }

            override fun showNotice(id: Long, message: String) = received {
                if (id != 0L && id == request && ime.isInputViewShown) voiceEditor.showDictationNotice(message)
            }

            override fun speech(id: Long, active: Boolean) = received {
                if (id == request && capturing) voiceEditor.updateVoiceSpeech(active)
            }

            override fun recordingLevel(id: Long, level: Float, bluetoothInput: Boolean) = received {
                if (id != request || !capturing) return@received
                this@RemoteKeyboardVoice.bluetoothInput = bluetoothInput
                voiceEditor.updateRecordingLevel(level)
            }

            override fun dictationHaptic(id: Long, kind: Int) = received {
                if (id == 0L || id != request || !ime.isInputViewShown) return@received
                val haptic = KeyboardDictationHaptic.entries.getOrNull(kind) ?: return@received
                ime.window?.window?.peekDecorView()?.performKeyboardDictationHaptic(haptic)
            }

            override fun volume(gesture: Long, action: Int) = received { handleVolume(gesture, action) }

            override fun improved(id: Long, delivery: Long, status: Int, text: String?) = received {
                val pending = improvement?.takeIf { it.id == id }
                val accepted = if (pending == null) false else {
                    improvement = null
                    val state = TextImprovementStatus.entries.getOrElse(status) { TextImprovementStatus.FAILED }
                    runCatching { pending.complete(TextImprovementResult(state, text)) }.getOrDefault(false)
                }
                if (delivery != 0L) send { inserted(it, delivery, accepted) }
            }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (connection !== this) return
            remote = IKeyboardEngine.Stub.asInterface(service)
            send { attach(it) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (connection === this) lostEngine()
        }

        override fun onBindingDied(name: ComponentName) {
            if (connection !== this) return
            lostEngine()
            disconnect()
            if (visible) bind()
        }

        override fun onNullBinding(name: ComponentName) {
            if (connection !== this) return
            lostEngine()
            disconnect()
        }
    }

    override fun setVisible(visible: Boolean) {
        if (this.visible == visible) return
        this.visible = visible
        if (visible) {
            bind()
            if (ready) send { attach(it) }
        } else {
            updateVolumeAvailability(false)
            screenAwake.release()
            discardPreparation()
            releaseIfIdle()
        }
    }

    override fun updateVolumeAvailability(available: Boolean) {
        val next = available && visible
        if (next == volumeAvailable) return
        volumeAvailable = next
        if (ready) send { setVolumeAvailable(it, next) }
    }

    override fun prepare(editor: Long) {
        val info = ime.currentInputEditorInfo ?: return
        if (active || preparation != null || unavailable(info) != null) return
        preparation = editor to info
        bind()
        if (connection == null || !activeEngine.acquire()) { preparation = null; return }
        if (ready) sendPrepare(editor, info)
    }

    override fun discardPreparation() {
        if (preparation == null) return
        preparation = null
        if (ready) send { discardPreparation(it) }
        if (!active) activeEngine.release()
    }

    override fun start(editor: Long, fixture: ByteArray?, trigger: DictationTrigger) {
        if (active) return
        val info = ime.currentInputEditorInfo
        val failure = unavailable(info)
        if (info == null || failure != null) {
            if (failure != null && !info?.packageName.isNullOrEmpty() &&
                !InputFieldFilter.isPasswordField(info) && !hasMicrophonePermission()) {
                // Only an explicit tap may take the user to the permission dialog.
                if (trigger == DictationTrigger.TAP && fixture == null && ime.isInputViewShown) {
                    val intent = Intent(ime, com.govorun.lite.ui.KeyboardMicrophoneActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        discardPreparation()
                        ime.startActivity(intent)
                        return
                    } catch (_: android.content.ActivityNotFoundException) {
                        // Fall back to the existing notice on restricted devices.
                    } catch (_: SecurityException) {
                        // Managed profiles can disallow launching activities from the IME.
                    }
                }
                voiceEditor.showDictationNotice(failure)
            }
            discardPreparation()
            show(VoicePhase.ERROR, failure ?: "Откройте поле для ввода")
            return
        }
        retainFailedDictation = info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 &&
            !ru.govorun.keyboard.isKeyboardLookup(info)
        voiceEditor.beginDictationEditSession()
        request = ++nextRequest
        val id = request
        val capture = CaptureStyle(trigger, info.packageName, editor)
        captureStyle = capture
        pendingStart = {
            capture.requestedStyle = if (dictationSettings?.automaticStyle(ime, info, trigger) == true)
                KeyboardEditStyle.DICTATION else DICTATION_STYLE_OFF
            sendStart(id, editor, info, fixture, trigger, capture.requestedStyle)
        }
        show(VoicePhase.CONNECTING, "Готовлю запись…")
        main.postDelayed(startTimeout, 5_000L)
        bind()
        if (connection == null || !activeEngine.acquire()) {
            abort("Не удалось подключить движок")
            return
        }
        if (ready) pendingStart?.also { pendingStart = null }?.invoke()
    }

    override val canEditRecordingField: Boolean
        get() = active && (capturing || phase == VoicePhase.CONNECTING) &&
            captureStyle?.let { voiceEditor.isRecordingEditor(it.editor) } == true

    override fun stop(improve: Boolean) {
        if (active) {
            if (ready) send { stop(it, request, improve) } else stopOnConnect = improve
        }
        discardPreparation()
    }

    override fun cancel() {
        if (active) abort("Отменено", VoicePhase.READY) else discardPreparation()
    }

    override fun improve(text: String, editor: EditorInfo, style: String?, completed: (TextImprovementResult) -> Boolean): (() -> Unit)? {
        val client = connection?.client ?: return null
        val engine = remote ?: return null
        if (!visible || !ready || active || improvement != null) return null
        val id = ++nextRequest
        improvement = Improvement(id, completed)
        try {
            engine.improve(client, id, editor.packageName.orEmpty(), editor.inputType, editor.imeOptions, text, style)
        } catch (_: RemoteException) {
            improvement = null
            lostEngine()
            return null
        }
        return {
            if (improvement?.id == id) {
                improvement = null
                send { cancelImprovement(it, id) }
            }
        }
    }

    override fun close() {
        visible = false
        clearRequest()
        disconnect()
        screenAwake.release()
        fixtureWriter.cancel()
    }

    private fun bind() {
        if (connection != null) return
        val next = Connection()
        connection = next
        // An open keyboard should not give the engine process the IME's priority.
        val bound = try {
            ime.bindService(Intent(ime, KeyboardEngineService::class.java), next,
                Context.BIND_AUTO_CREATE or Context.BIND_WAIVE_PRIORITY)
        } catch (_: SecurityException) {
            false
        }
        if (!bound) {
            disconnect()
            lostEngine()
        }
    }

    private fun disconnect() {
        improvement = null
        activeEngine.release()
        val previous = connection ?: return
        connection = null
        remote?.let { runCatching { it.detach(previous.client) } }
        remote = null
        ready = false
        dictationSettings = null
        volume = null
        // Android may reject the bind before registering the connection.
        try {
            ime.unbindService(previous)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun send(action: IKeyboardEngine.(IKeyboardClient) -> Unit) {
        val client = connection?.client ?: return
        try {
            remote?.action(client)
        } catch (_: RemoteException) {
            lostEngine()
        }
    }

    private fun lostEngine() {
        activeEngine.release()
        remote = null
        ready = false
        dictationSettings = null
        volume = null
        preparation = null
        improvement?.also {
            improvement = null
            it.complete(TextImprovementResult(TextImprovementStatus.NOT_READY))
        }
        if (active) {
            clearRequest()
            show(VoicePhase.ERROR, "Связь с движком прервалась")
        } else if (visible) render(message, keepScreenOn)
        releaseIfIdle()
    }

    private fun abort(status: String, next: VoicePhase = VoicePhase.ERROR) {
        val id = request
        clearRequest()
        if (ready) send { cancel(it, id) }
        discardPreparation()
        show(next, status)
        releaseIfIdle()
    }

    private fun clearRequest() {
        main.removeCallbacks(startTimeout)
        request = 0L
        captureStyle = null
        preparation = null
        activeEngine.release()
        pendingStart = null
        stopOnConnect = null
    }

    private fun releaseIfIdle() {
        if (!visible && !active) disconnect()
    }

    private fun show(next: VoicePhase, status: String, awake: Boolean = false, styleCapabilityChanged: Boolean = false) {
        val changed = phase != next || message != status || keepScreenOn != awake || styleCapabilityChanged
        phase = next
        if (!capturing) bluetoothInput = false
        if (changed) {
            message = status
            keepScreenOn = awake
            render(status, awake)
        }
        val flags = ime.window?.window?.attributes?.flags ?: 0
        screenAwake.setActive(visible && awake && flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    private fun sendPrepare(editor: Long, info: EditorInfo) =
        send { prepare(it, editor, info.packageName, info.inputType, info.imeOptions) }

    private fun sendStart(id: Long, editor: Long, info: EditorInfo, pcm: ByteArray?,
                          trigger: DictationTrigger, style: String?) {
        if (pcm == null) {
            send { start(it, id, editor, info.packageName, info.inputType, info.imeOptions, info.fieldId, null, trigger.ordinal, style) }
            return
        }
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrElse {
            abort("Не удалось передать запись")
            return
        }
        val (read, write) = pipe
        val output = ParcelFileDescriptor.AutoCloseOutputStream(write)
        fixtureWriter.launch {
            runCatching { output.use { it.write(pcm) } }
        }.invokeOnCompletion { runCatching { output.close() } }
        read.use { fd -> send { start(it, id, editor, info.packageName, info.inputType, info.imeOptions, info.fieldId, fd, trigger.ordinal, style) } }
    }

    private fun handleVolume(gesture: Long, action: Int) {
        when (action) {
            KeyboardEngineService.VOLUME_PREPARE -> {
                volume?.target?.discard?.invoke()
                volume = voiceEditor.prepareVolumeHold()?.let { VolumeGesture(gesture, it) }
            }
            KeyboardEngineService.VOLUME_START -> volume?.takeIf { it.id == gesture }?.let {
                it.stop = it.target.start()
                if (it.stop == null) it.target.discard()
            }
            KeyboardEngineService.VOLUME_DISCARD, KeyboardEngineService.VOLUME_STOP ->
                volume?.takeIf { it.id == gesture }?.let {
                    volume = null
                    it.stop?.invoke() ?: it.target.discard()
                }
        }
    }

    private fun hasMicrophonePermission() =
        ime.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun unavailable(info: EditorInfo?): String? = when {
        info?.packageName.isNullOrEmpty() || InputFieldFilter.isPasswordField(info) ->
            "Голос недоступен для этого поля"
        !hasMicrophonePermission() ->
            "Разрешите микрофон в настройках Говоруна"
        else -> null
    }
}
