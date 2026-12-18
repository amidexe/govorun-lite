// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.*
import android.inputmethodservice.InputMethodService
import android.os.*
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.*
import android.widget.*
import ru.govorun.keyboard.dictation.DictationEditor
import ru.govorun.keyboard.dictation.DictationTarget
import ru.govorun.keyboard.dictation.onTranscript
import ru.govorun.keyboard.dictation.prepareDictationTarget
import ru.govorun.keyboard.editor.*
import ru.govorun.keyboard.suggestions.*
import ru.govorun.keyboard.ui.*

class KeyboardService : InputMethodService(), KeyboardVoiceEditor {
    companion object { @Volatile var instance: KeyboardService? = null; private set }
    internal val main = Handler(Looper.getMainLooper())
    internal val decodeWorker = KeyboardWorkers.single("KeyboardGestures")
    internal val swipeSession = KeyboardSwipeSession(this)
    @Volatile private var swipePreparationLanguage: String? = null
    internal val properNames by lazy { PersonalDictionary.profile(this).properNames }
    internal val typedSuggestions by lazy { TypedSuggestionWorker(this, properNames) { suggestionFilter } }
    internal var reviseWord = false
    internal val wordEdit = EditorWordState()
    internal val suggestions = SuggestionState()
    internal var pendingTypedKey: Pair<Long, Long>? = null
    private var restoreTyped: Runnable? = null
    // The local service supplies edit availability separately from the editor text.
    internal var waitingForInitialSettings = true
    internal val refreshParagraphAction = Runnable {
        if (headerInitialized && header.commandBar.settleOpening()) refreshBar()
        updateParagraphAction()
    }
    internal var suggestImprovements = true
    internal val expireCaretRow = Runnable {
        if (suggestions.expireCaretHold() && visible) refreshBar()
    }
    internal val refreshTyped = Runnable {
        val revise = reviseWord
        val wordsRequested = pendingTypedSuggestions || revise
        val typedAt = pendingTypedKey?.takeIf { it.first == revision && pendingTypedSuggestions && !revise }?.second
        pendingTypedKey = null
        reviseWord = false
        pendingTypedSuggestions = false
        suggestTypedWord(revise, wordsRequested, typedAt = typedAt)
    }
    lateinit var surface: KeyboardSurface; internal set
    internal lateinit var root: LinearLayout
    lateinit var header: KeyboardHeader; internal set
    internal lateinit var voice: Dictation
    internal var status = "Готово"
    internal var epoch = 0L
    internal fun captureEditor(): EditorTarget? {
        val connection = currentInputConnection ?: return null
        val info = currentInputEditorInfo ?: return null
        return if (visible) EditorTarget(epoch, connection, info) else null
    }
    internal fun ownsEditor(target: EditorTarget) =
        visible && target.matches(epoch, currentInputConnection, currentInputEditorInfo)
    internal var revision = 0L
    internal var visible = false
        set(value) {
            if (field != value) typedSuggestions.setKeyboardVisible(value)
            field = value
        }
    internal var password = false
    internal var privateMode = false
    @Volatile internal var inlineSpellingLanguage: String? = null
    internal val russianContextTail = Regex("""(?<![\p{L}\p{N}])([а-яё]{1,64})[ \t]*$""", RegexOption.IGNORE_CASE)
    internal var capsLock = false
    internal var shift = false
    internal var shiftTime = 0L
    internal var lastDecodeRejection = 0
    internal val queuedSwipes = ArrayDeque<SwipeRequest>()
    internal var decodingSwipeRevision: Long? = null
    internal var pendingTypedSuggestions = false
    internal data class SpaceTap(val end: Int, val time: Long, val punctuation: Char? = null)
    internal var spaceTap: SpaceTap? = null
    internal val gestures = EditorGestures()
    internal val suggestionFilter by lazy { KeyboardProfanityFilter(assets) }
    private val systemDictionaryState = lazy {
        SystemUserDictionary(contentResolver, main) {
            typedSuggestions.boundaryCorrection.discardBoundary()
            if (visible && surfaceInitialized) {
                if (suggestions.offer.systemWords.isNotEmpty()) {
                    suggestions.clearWords()
                    refreshBar()
                }
                scheduleTypedRefresh()
            }
        }
    }
    internal val systemDictionary by systemDictionaryState
    private val reloadAppearance = Runnable {
        if (::surface.isInitialized) {
            val russian = Appearance.prefs(this).getString("language", "ru") != "en"
            if (russian == surface.russian) resize() else applyKeyboardLanguage(russian)
        }
    }
    // Coalesce callbacks for preferences saved in the same transaction.
    private val refreshWordMode = Runnable { refreshWordSuggestions() }
    private val preferenceListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs,key ->
        if (key == HardwareKeyboardMode.PREF || key == null) main.post { onHardwareKeyboardModeChanged() }
        if (key == COMPACT_IN_LANDSCAPE || key == FLOATING_LANDSCAPE_DOCK || key == FLOATING_AUTO_COLLAPSE) main.post { refreshKeyboardSettings() }
        if (key == KEY_RECORDING_EFFECT) main.post { refreshBar() }
        if (key == KeyboardPreferences.SYSTEM_USER_DICTIONARY || key == null) main.post { refreshSystemDictionary() }
        if(key in listOf("mode","color","numbers","borders",KeyboardPreferences.HEIGHT,
                KeyboardPreferences.PORTRAIT_HEIGHT,KeyboardPreferences.LANDSCAPE_HEIGHT,"language",KeyboardPreferences.FONT,KeyboardTypography.WEIGHT,
                EMOJI_KEY_IN_LETTERS,KeyboardPreferences.SWAP_COMMA_AND_UTILITY,FLOATING_LANDSCAPE_DOCK)) {
            main.removeCallbacks(reloadAppearance);main.post(reloadAppearance)
        }
        if (key in KeyboardPreferences.bottomPositionKeys && ::root.isInitialized) root.requestApplyInsets()
        if (key in listOf(KeyboardPreferences.SYMBOL_HINTS,
                KeyboardPreferences.LONG_PRESS_DIGITS, KeyboardPreferences.SYMBOL_HOLD_MS, KeyboardPreferences.KEY_DEPTH,
                KeyboardPreferences.LANGUAGE_SWIPE)) {
            main.post { if (::surface.isInitialized) surface.invalidate() }
        }
        if (key == KeyboardPreferences.KEY_PRESS_PREVIEW || key == null) {
            main.post {
                if (::surface.isInitialized) {
                    surface.releasedPreview = null
                    (surface.overlayHost ?: surface).invalidate()
                }
            }
        }
        if (key == TrailStyle.PREF) main.post { if (::root.isInitialized) root.invalidate() }
        if(key=="learn_words")main.post { PersonalDictionary.invalidatePendingLearning(this);revision++;clearSlate() }
        if (key == KeyboardPreferences.CAPITALS || key == null) main.post { if (visible) refreshCase() }
        if (key == KeyboardPreferences.AUTO_COMMANDS || key == null) main.post { if (visible) refreshBar() }
        if (WordSuggestionMode.affectedBy(key)) {
            main.removeCallbacks(refreshWordMode)
            main.post(refreshWordMode)
        }
        if (key == KeyboardPreferences.SUGGEST_IMPROVEMENTS || key == null) main.post {
            suggestImprovements = KeyboardPreferences.suggestImprovements(prefs)
            editing.showParagraph(null)
            main.removeCallbacks(refreshParagraphAction)
            if (visible) { refreshBar(); scheduleTypedRefresh() }
        }
        if (key == KeyboardPreferences.DYNAMIC_SUGGESTIONS || key == null) main.post {
            if (headerInitialized) {
                header.suggestions.dynamic = KeyboardPreferences.dynamicSuggestions(prefs)
                refreshBar()
            }
        }
        if (key == "learn_words" && !Appearance.prefs(this).getBoolean("learn_words", true)) main.post { discardRecentLearning() }
        if (KeyboardCommandLayout.isPreference(key) || KeyboardEditingStyles.isPreference(key)) main.post { refreshBar() }
        if (key in KeyboardClipboardPreferences.keys) {
            val disabled = key == CLIPBOARD_HISTORY && !prefs.getBoolean(CLIPBOARD_HISTORY, false)
            main.post {
                if (disabled && clipboardHistory.isInitialized()) clipboardHistory.value.disable()
                syncClipboard()
                if (clipboardHistory.isInitialized()) clipboardHistory.value.settingsChanged()
            }
        }
        if (key == KeyboardPreferences.PROFANITY) main.post { revision++; clearSlate() }
        if (key == KeyboardPreferences.PERIOD || key == KeyboardPreferences.PUNCTUATION_SPACES)
            main.post { spaceTap = null; refreshCase() }
        if (key == KeyboardPreferences.WORD_SWIPE || key == null) main.post {
            scheduleSwipePreparation()
            if (!decodeWorker.isShutdown && !prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true)) {
                decodeWorker.execute {
                    if (!prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true)) swipeSession.release()
                }
            }
        }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_ON) scheduleHeaderRefresh()
            else { invalidateEditor(); voice.stop() }
        }
    }
    override fun onCreate() {
        super.onCreate(); instance = this
        syncClipboardHistory()
        val prefs = Appearance.prefs(this)
        suggestImprovements = KeyboardPreferences.suggestImprovements(prefs)
        val language = if (prefs.getString("language", "ru") == "en") "en" else "ru"
        typedSuggestions.prepareAutoCorrection(language)
        scheduleSwipePreparation(language)
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        voice = Dictation(this, { text, recording ->
            if (voice.phase != VoicePhase.PROCESSING) dictationEditor.finishProcessing()
            if (!voice.active) dictationTarget = null
            status = text
            keepScreenOn(recording && visible)
            refreshBar()
            if (!voice.active && visible) scheduleTypedRefresh()
        }, ::onTranscript)
        val screenEvents = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, screenEvents, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, screenEvents)

    }
    override fun onEvaluateFullscreenMode() = false
    override fun onComputeInsets(outInsets: android.inputmethodservice.InputMethodService.Insets) {
        super.onComputeInsets(outInsets)
        if (::root.isInitialized && isInputViewShown) keyboardWindowInsets(root, outInsets, ::surface.isInitialized && surface.compact)
    }

    internal fun keepScreenOn(recording: Boolean) {
        val imeWindow = window.window?.takeIf { it.decorView.isAttachedToWindow } ?: return
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (recording) imeWindow.addFlags(flag) else imeWindow.clearFlags(flag)
    }
    override fun onCreateInputView(): View = createKeyboardInputView()
    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        val identity = info?.let { EditorIdentity(it.packageName, it.fieldId, it.inputType, it.imeOptions) }
        val sameEditor = restarting && visible && identity != null && identity == editorIdentity
        val resumed = sameEditor && !password && typedCorrectionEnabled() && currentInputConnection?.let(backspace::resumeAfterRestart) == true
        inputMeter.start(info, restarting && identity != null && identity == editorIdentity)
        editorIdentity = identity
        val recording = dictationTarget.takeIf { restarting && visible && voice.active && !privateMode }
        invalidateEditor(preserveTypedWord = resumed, sameEditor = sameEditor)
        val next = if (recording != null) captureEditor() else null
        if (recording != null && next != null && recording.resumeEmptyField(next)) {
            dictationTarget = recording
        } else voice.stop()
        password = isKeyboardPasswordInput(info?.inputType ?: 0)
        privateMode = password || (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        refreshSystemDictionary()
        if (resumed) currentInputConnection?.let(::prepareTypedBoundary)
        if (privateMode) discardRecentLearning()
        if (!restarting || !visible) resetShift()
    }

    private fun refreshSystemDictionary() {
        if (canReadSystemDictionary()) systemDictionary.refresh()
        else if (systemDictionaryState.isInitialized() &&
            !KeyboardPreferences.systemUserDictionaryEnabled(Appearance.prefs(this))) systemDictionary.disable()
    }
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!visible) portraitDockFloating = false
        surface.compact = keyboardLayout.onEditorStart(
            info, restarting && visible, surface.compact, hardwareKeyboardMode(), landscapeOpensCompact(),
        )
        val opening = !visible || !restarting
        visible = true
        voice.setVisible(true)
        warmTemplates()
        val cls = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        val variation=(info?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION
        surface.numericKeyboard = when (cls) {
            InputType.TYPE_CLASS_NUMBER -> NumericKeyboard.NUMBER
            InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> NumericKeyboard.PHONE_OR_DATETIME
            else -> null
        }
        if (!restarting) surface.page = KeyboardPage.LETTERS
        applyKeyboardLanguage(keyboardLanguages.initialLanguage(surface.russian))
        surface.rawKeyEditor = info.expectsRawKeys()
        surface.privateField = password; surface.emojiHistoryAllowed = !privateMode; surface.emoji = false
        surface.punctuation=when(variation) { InputType.TYPE_TEXT_VARIATION_URI -> "/"; InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "@"; else -> "," }
        if(!voice.active) status="Готово"
        restoreEditorHeader(info, opening)
        refreshCase(); resize()
        restoreVisibleTypedSuggestions()
    }

    internal fun restoreVisibleTypedSuggestions(expectedCaret: Int? = null) {
        restoreTyped?.let(main::removeCallbacks)
        restoreTyped = null
        val editor = captureEditor() ?: return
        if (surface.compact || surface.numeric || password) return
        val startRevision = revision
        restoreTyped = Runnable {
            restoreTyped = null
            if (ownsEditor(editor) && revision == startRevision && !pendingTypedSuggestions && !reviseWord) {
                if (expectedCaret == null) {
                    suggestTypedWord(revise = false, wordsRequested = true, restoringEditor = true)
                } else if (EditorOps.position(editor.connection) == (expectedCaret to expectedCaret)) {
                    if (editing.typedCaret != expectedCaret) recheckTypingOffer()
                    historyLearning.cancelTypedEdits(editor.connection, expectedCaret)
                    reviseWordAtCursor()
                }
            }
        }.also { main.postDelayed(it, if (expectedCaret == null) 0L else 150L) }
    }

    override fun onFinishInputView(finishingInput: Boolean) { if (finishingInput) finishTypedWord(); visible = false; swipePreparationLanguage = null; resetShift(); voice.setVisible(false); invalidateEditor(); voice.stop(); super.onFinishInputView(finishingInput) }
    override fun onWindowHidden() { visible = false; swipePreparationLanguage = null; resetShift(); voice.setVisible(false); invalidateEditor(); voice.stop(); super.onWindowHidden() }

    internal fun scheduleSwipePreparation(startingLanguage: String? = null) {
        if (decodeWorker.isShutdown) return
        val prefs = Appearance.prefs(this)
        val language = when {
            !prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true) -> null
            startingLanguage != null -> startingLanguage
            visible && !password && surfaceInitialized && surface.acceptsWordSwipes ->
                if (surface.russian) "ru" else "en"
            else -> null
        }
        if (swipePreparationLanguage == language) return
        swipePreparationLanguage = language
        if (language == null) return
        decodeWorker.execute {
            if (swipePreparationLanguage == language && prefs.getBoolean(KeyboardPreferences.WORD_SWIPE, true)) {
                withSwipeDecoder { swipeSession.prepare(language) }
            }
        }
    }
    override fun onFinishInput() { finishTypedWord(); invalidateEditor(); voice.stop(); super.onFinishInput(); editorIdentity = null }
    internal val backspace = BackspaceEditing()

    private data class EditorIdentity(val app: String?, val field: Int, val type: Int, val options: Int)
    private var editorIdentity: EditorIdentity? = null
    internal val learningWorker by lazy { KeyboardWorkers.single("KeyboardPersonalHistory") }
    internal val historyLearning by lazy { KeyboardLearning(this, main) { action -> learningWorker.execute(action) } }
    internal val flushPersonalContinuations = Runnable { flushContinuations() }

    internal data class TypedWordObservation(val connection: InputConnection, val end: Int,
        val language: String, val word: String, val history: List<String>)

    internal var typedDigit: AcceptedCandidate? = null

    internal val keyboardLanguages by lazy { KeyboardLanguages(this) }

    override fun onCurrentInputMethodSubtypeChanged(subtype: android.view.inputmethod.InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(subtype)
        keyboardLanguages.systemLanguage(subtype)?.let(::applyKeyboardLanguage)
    }

    internal val inputMeter by lazy { KeyboardInputMeter(application as? KeyboardStatisticsHost) }
    internal var headerRefreshScheduled = false


    internal var lastAutoCorrection: Pair<Long, ru.govorun.input.WordComposition.Correction>? = null

    // Reuse the edits already made by this IME. They belong only to the current editable field.
    internal val reviewableCorrections = ArrayDeque<ru.govorun.input.WordComposition.Correction>()

    internal val keyboardEditMaximumCharacters get() = (application as EmbeddedVoiceProvider).keyboardEditMaximumCharacters

    internal val textImprovement = lazy {
        KeyboardTextImprovement(
            maximumCharacters = keyboardEditMaximumCharacters,
            connection = { currentInputConnection.takeIf { canImproveText() } },
            deliveryConnection = { currentInputConnection.takeIf { visible && !privateMode && isKeyboardToolTextField(currentInputEditorInfo) } },
            editor = { currentInputEditorInfo.takeIf(::isKeyboardToolTextField) },
            request = { text, info, style, completed -> voice.improve(text, info, style, completed) },
            onStateChanged = { refreshBar() },
            onApplied = { afterToolEdit() },
            onTooShort = { header.showEditMinimum(it) },
            feedback = ::improvementFeedback,
            fieldEpoch = { epoch },
        )
    }


    fun choose(word: String): Unit = commitCandidate(word)
    internal val dictationEditor = DictationEditor()
    internal var dictationTarget: DictationTarget? = null

    internal val keyboardLayout by lazy {
        (applicationContext as EmbeddedVoiceProvider).createKeyboardLayout()
    }
    internal var portraitDockFloating = false

    override fun onEvaluateInputViewShown(): Boolean =
        super.onEvaluateInputViewShown() || hardwareKeyboardMode() != HardwareKeyboardMode.SYSTEM

    // Android also checks for a physical keyboard when handling implicit show requests.
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean =
        super.onShowInputRequested(flags, configChange) || hardwareKeyboardMode() != HardwareKeyboardMode.SYSTEM

    override fun refreshKeyboardSettings(): Unit = applyPanelSettings()

    internal var renderedPalette: Palette? = null
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle) =
        if (headerInitialized && header.floating) null
        else KeyboardInlineAutofill.request(this, Appearance.palette(this))

    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        if (!currentInputStarted || !visible || !headerInitialized) return false
        // A manual Autofill request can return a provider action in any text field.
        header.inlineAutofill.show(response.inlineSuggestions)
        return response.inlineSuggestions.isNotEmpty()
    }

    internal var toolPane: android.widget.FrameLayout? = null
    internal var clipboardPanel: KeyboardClipboardPanel? = null
    internal val quickPaste by lazy { KeyboardQuickPaste(this, ::scheduleHeaderRefresh) }
    internal val clipboardLinkCleaner by lazy { ClipboardLinkCleaner.load(assets) }
    internal val clipboardHistory = lazy {
        KeyboardClipboard(this, isPinned = { text -> templates.current().any { it.text == text } },
            canCollect = { (editorIdentity == null || !privateMode) &&
                android.content.ComponentName.unflattenFromString(android.provider.Settings.Secure.getString(
                    contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty())?.packageName == packageName }) {
            clipboardPanel?.historyChanged()
        }
    }
    internal var loadingTemplates = false
    internal val templates by lazy { KeyboardTemplates.get(this) }

    override fun prepareVolumeHold(): PreparedVolumeHold? {
        if (!isInputViewShown || !headerInitialized || !header.canStartVolumeHold()) return null
        val panel = header
        val connection = currentInputConnection ?: return null
        val editor = currentInputEditorInfo ?: return null
        val field = epoch
        panel.prepareVolumeHold()
        return PreparedVolumeHold(start = {
            if (visible && epoch == field && header === panel &&
                currentInputConnection === connection && currentInputEditorInfo === editor) panel.startVolumeHold() else null
        }, discard = panel::discardVolumePreparation)
    }

    override fun updateVoiceSpeech(active: Boolean) {
        if (::header.isInitialized) header.recordingBar.setSpeechActive(active)
    }

    override fun updateRecordingLevel(level: Float) {
        if (::header.isInitialized) header.recordingBar.setSpeechLevel(level, voice.bluetoothInput)
    }

    override fun showDictationNotice(message: String) {
        if (::header.isInitialized && header.isShown) header.showNotice(message)
    }

    override fun isRecordingEditor(editor: Long) = !password &&
        dictationTarget?.let { it.recordingEpoch == editor && ownsEditor(it.field) } == true

    override fun beginDictationEditSession() {
        dictationEditor.beginDictation()
        dictationTarget = prepareDictationTarget()
    }

    override fun rememberDeliveredEdit(editor: Long, text: String, original: String) {
        if (!isRecordingEditor(editor) || privateMode || !isKeyboardToolTextField(currentInputEditorInfo)) return
        textImprovement.value.confirmInsertion(text, original)
        refreshBar()
    }

    override fun signalDictationStylingFailure() {
        if (::header.isInitialized && header.isShown) header.signalDictationStylingFailure()
    }

    internal var editorAction: KeyboardLocalAction? = null
    internal var actionTask: Runnable? = null
    internal var aliasEnd: Int? = null
    internal var aliasWaitingForTemplates: InputConnection? = null
    internal var deletionCandidate: Pair<InputConnection, String>? = null
    internal val deletionUndo = ArrayDeque<KeyboardDeletionSnapshot.Swipe>()

    internal val editing = EditingState()

    internal val textEditHost get() = application as EmbeddedVoiceProvider

    override fun onUpdateSelection(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int) {
        super.onUpdateSelection(a,b,c,d,e,f)
        handleSelectionUpdate(a, b, c, d, e, f)
    }
    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        if (::surface.isInitialized) {
            refreshKeyboardLayout()
            resize()
        }
    }
    override fun onDestroy() {
        try {
            // Android can finish an active editor here and enqueue its final learning writes.
            super.onDestroy()
        } finally {
            visible = false
            invalidateEditor()
            if (clipboardHistory.isInitialized()) clipboardHistory.value.close()
            quickPaste.listen(false)
            if (::header.isInitialized) header.disposeTools()
            voice.close()
            keepScreenOn(false)
            unregisterReceiver(screenReceiver)
            Appearance.prefs(this).unregisterOnSharedPreferenceChangeListener(preferenceListener)
            main.removeCallbacks(reloadAppearance)
            main.removeCallbacks(refreshTyped)
            main.removeCallbacks(refreshWordMode)
            main.removeCallbacks(flushPersonalContinuations)
            if (systemDictionaryState.isInitialized()) systemDictionary.close()
            typedSuggestions.close()
            historyLearning.discardPending()
            learningWorker.shutdown()
            swipePreparationLanguage = null
            decodeWorker.execute(swipeSession::release)
            decodeWorker.shutdown()
            instance = null
        }
    }
    internal val headerInitialized get() = ::header.isInitialized
    internal val surfaceInitialized get() = ::surface.isInitialized
    internal val rootInitialized get() = ::root.isInitialized
}
