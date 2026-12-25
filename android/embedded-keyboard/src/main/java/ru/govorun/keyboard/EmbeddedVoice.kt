package ru.govorun.keyboard

import android.content.Context
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import com.product.ui.ProductTextStyleItem

/** Port implemented by the application that embeds this keyboard. */
interface EmbeddedVoiceProvider {
    fun createVoice(
        service: InputMethodService,
        editor: KeyboardVoiceEditor,
        render: (String, Boolean) -> Unit,
        insert: (Long, String, DictationInsertionKind) -> Boolean,
    ): EmbeddedVoice

    fun createBird(context: Context): EmbeddedBird
    fun createKeyboardLayout(): EmbeddedKeyboardLayout
    fun openKeyboardSetupIfNeeded(context: Context): Boolean
    fun openKeyboardPanelSettings(context: Context)
    fun openDictationControls(context: Context)
    fun openGovorun(context: Context)
    fun openKeyboardEditAccess(context: Context, subscription: Boolean)
    val keyboardControlsOnLeft: Boolean get() = false
    val keyboardLinkCleaningEnabled: Boolean get() = false
    suspend fun readKeyboardLinkCleaning(): Boolean? = keyboardLinkCleaningEnabled
    suspend fun setKeyboardLinkCleaning(enabled: Boolean): Boolean = false
    fun compactKeyboardOnVolumeHold(): Boolean
    val keyboardEditMinimumCharacters: Int
    val keyboardEditMaximumCharacters: Int
    val keyboardSmartEditsAvailable: Boolean
    fun keyboardEditNetworkNotice(context: Context): ProductTextStyleItem? = null
    val keyboardEditNeedsSubscription: Boolean get() = false
    fun keyboardEditStyles(): List<KeyboardEditStyle> = emptyList()
    val keyboardUsesOwnServer: Boolean get() = keyboardEditStyles().firstOrNull()?.selfHosted == true
    suspend fun keyboardToolbarSettings() = KeyboardToolbarSnapshot(keyboardEditStyles(), keyboardControlsOnLeft, keyboardUsesOwnServer)
    suspend fun setKeyboardControlsOnLeft(onLeft: Boolean): Boolean
    /** Called off the IME thread with an explicitly selected term. */
    fun addDictationTerm(term: String): DictationTermResult = DictationTermResult.FAILED
    fun keyboardStatusTypeface(context: Context): Typeface?
    @Composable
    fun KeyboardSettingsTheme(content: @Composable () -> Unit)

    @Composable
    fun keyboardBackupDestination(
        owner: androidx.activity.ComponentActivity,
        onChanged: () -> Unit,
    ): com.product.ui.SettingsDestination
}

enum class DictationTermResult { ADDED, ALREADY_PRESENT, INVALID, FAILED }

/** Callbacks into the current IME editor; the application never has to inspect keyboard views. */
interface KeyboardVoiceEditor {
    fun prepareVolumeHold(): PreparedVolumeHold?
    fun refreshKeyboardSettings()
    fun updateVoiceSpeech(active: Boolean)
    fun updateRecordingLevel(level: Float)
    fun showDictationNotice(message: String)
    fun isRecordingEditor(editor: Long): Boolean
    fun beginDictationEditSession()
    fun rememberDeliveredEdit(editor: Long, text: String, original: String)
    fun signalDictationStylingFailure()
}

class PreparedVolumeHold(val start: () -> (() -> Unit)?, val discard: () -> Unit)

interface EmbeddedKeyboardLayout {
    fun onEditorStart(
        info: EditorInfo?,
        restarting: Boolean,
        compact: Boolean,
        hardwareMode: HardwareKeyboardMode,
        landscapeOpensCompact: Boolean? = null,
    ): Boolean
    fun onManualChange(info: EditorInfo?, compact: Boolean)
    fun onPreferencesChanged(
        info: EditorInfo?,
        compact: Boolean,
        hardwareMode: HardwareKeyboardMode,
        landscapeOpensCompact: Boolean? = null,
    ): Boolean
}

interface EmbeddedBird {
    val view: View
    val onLeft: Boolean
    val displayedInk: Int
    fun render(phase: VoicePhase, foreground: Int, automatic: Boolean = false)
}

interface EmbeddedVoice : AutoCloseable {
    val phase: VoicePhase
    val active: Boolean
    val capturing: Boolean
    val bluetoothInput: Boolean get() = false
    fun setVisible(visible: Boolean)
    fun updateVolumeAvailability(available: Boolean)
    fun prepare(editor: Long)
    fun discardPreparation()
    fun start(editor: Long, fixture: ByteArray? = null, trigger: DictationTrigger = DictationTrigger.TAP)
    val dictationStylingEnabled: Boolean? get() = null
    val displayedDictationStyling: Boolean? get() = dictationStylingEnabled
    val dictationStyleBlock: String? get() = null
    fun toggleDictationStyling(): Boolean = false
    val dictationStyleName: String? get() = null
    val canEditRecordingField: Boolean get() = capturing || phase == VoicePhase.CONNECTING
    fun stop(improve: Boolean = false)
    fun cancel()
    fun improve(text: String, editor: EditorInfo, style: String?,
                completed: (TextImprovementResult) -> Boolean): (() -> Unit)? = null
}

// Sent over the keyboard service interface by ordinal. Append new values only.
enum class TextImprovementStatus {
    OK, UNCHANGED, UNAVAILABLE, FAILED, TOO_SHORT, DISABLED_APP, TOO_LONG,
    OFFLINE, TIMEOUT, BUSY, INVALID_RESPONSE, NOT_READY, CONNECTION_FAILED, SERVICE_UNAVAILABLE,
}
data class KeyboardToolbarSnapshot(val styles: List<KeyboardEditStyle>, val birdOnLeft: Boolean,
                                   val selfHosted: Boolean = styles.firstOrNull()?.selfHosted == true)

data class KeyboardEditStyle(val id: String, val name: String, val selfHosted: Boolean = false) {
    companion object {
        const val MINIMAL = "proofread"
        const val DICTATION = "dictation:current"
    }
}
data class TextImprovementResult(val status: TextImprovementStatus, val text: String? = null)

enum class DictationTrigger { TAP, SCREEN_HOLD, VOLUME_HOLD }
const val DICTATION_STYLE_OFF = "off"

// Keep the first two values compatible with the previous AIDL completion flag.
enum class DictationInsertionKind { FRAGMENT, FINAL, SUFFIX, UNTRACKED }

enum class VoicePhase { READY, CONNECTING, LISTENING, PROCESSING, ERROR }

object RecoveryText {
    var text: String = ""
        private set
    private var failures = 0L
    private var retainFailedText = true

    fun insertForField(retain: Boolean, insert: () -> Boolean): Boolean {
        val previous = retainFailedText
        retainFailedText = retain
        return try { insert() } finally { retainFailedText = previous }
    }

    fun keep(value: String) {
        failures++
        if (!retainFailedText) return
        text = (if (text.isEmpty()) value else "$text $value").take(16_000)
    }

    fun clear() { text = "" }

    /** KeyboardService commits synchronously, or keeps the text when its editor changed or rejects it. */
    internal fun didInsert(text: String, commit: () -> Unit): Boolean {
        val before = failures
        try {
            commit()
        } catch (_: RuntimeException) {
            if (before == failures) keep(text)
        }
        return before == failures
    }
}

/** Adapts the keyboard surface to the application voice port. */
class Dictation(
    context: KeyboardService,
    render: (String, Boolean) -> Unit,
    deliver: (Long, String, DictationInsertionKind) -> Boolean,
) : EmbeddedVoice by (context.applicationContext as EmbeddedVoiceProvider).createVoice(
    context, context, render, deliver,
)
